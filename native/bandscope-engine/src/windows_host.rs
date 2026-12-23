//! Windows 版デスクトップアプリ用のホスト機能 (WinUSB 経由の RTL2832U アクセスとスリープ抑止)。
//!
//! チューナー制御・レジスタ手順は Android 版と共通の Kotlin 側にあり、ここでは
//! Android の `UsbManager` / `UsbDeviceConnection` / `UsbRequest` に当たる最小限の転送だけを提供する。

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use nusb::transfer::{Control, ControlType, Direction, EndpointType, Queue, Recipient, RequestBuffer, TransferError};
use nusb::{DeviceInfo, Interface};
use std::collections::HashMap;
use std::future::Future;
use std::pin::pin;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};
use std::task::{Context, Poll, Wake, Waker};
use std::thread::{self, Thread};
use std::time::{Duration, Instant};
use windows_sys::Win32::System::Power::{
    SetThreadExecutionState, ES_CONTINUOUS, ES_DISPLAY_REQUIRED, ES_SYSTEM_REQUIRED,
};
use windows_sys::Win32::System::Registry::{RegGetValueW, HKEY_LOCAL_MACHINE, RRF_RT_REG_SZ};

const READ_TIMEOUT: i32 = -1;
const READ_ERROR: i32 = -2;

struct UsbConnection {
    interface: Interface,
    bulk_in: u8,
    /// 受信スレッドだけが触る。制御転送は別スレッドから並行して呼べる
    stream: Mutex<Option<Queue<RequestBuffer>>>,
}

fn connections() -> &'static Mutex<HashMap<i64, Arc<UsbConnection>>> {
    static CONNECTIONS: OnceLock<Mutex<HashMap<i64, Arc<UsbConnection>>>> = OnceLock::new();
    CONNECTIONS.get_or_init(Default::default)
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn connection(handle: jlong) -> Option<Arc<UsbConnection>> {
    lock(connections()).get(&handle).cloned()
}

struct ThreadWaker(Thread);

impl Wake for ThreadWaker {
    fn wake(self: Arc<Self>) {
        self.0.unpark();
    }
}

fn block_on_timeout<F: Future>(future: F, timeout: Duration) -> Option<F::Output> {
    let deadline = Instant::now() + timeout;
    let waker = Waker::from(Arc::new(ThreadWaker(thread::current())));
    let mut cx = Context::from_waker(&waker);
    let mut future = pin!(future);
    loop {
        if let Poll::Ready(out) = future.as_mut().poll(&mut cx) {
            return Some(out);
        }
        let left = deadline.saturating_duration_since(Instant::now());
        if left.is_zero() {
            return None;
        }
        thread::park_timeout(left);
    }
}

fn reg_string(subkey: &str, value: &str) -> Option<String> {
    let wide = |s: &str| s.encode_utf16().chain([0]).collect::<Vec<u16>>();
    let (key, name) = (wide(subkey), wide(value));
    let mut buf = [0u16; 512];
    let mut bytes = std::mem::size_of_val(&buf) as u32;
    // SAFETY: 文字列は NUL 終端済みで、bytes は buf の実サイズ
    let status = unsafe {
        RegGetValueW(
            HKEY_LOCAL_MACHINE,
            key.as_ptr(),
            name.as_ptr(),
            RRF_RT_REG_SZ,
            std::ptr::null_mut(),
            buf.as_mut_ptr().cast(),
            &mut bytes,
        )
    };
    if status != 0 {
        return None;
    }
    let len = (bytes as usize / 2).min(buf.len());
    let text = String::from_utf16_lossy(&buf[..len]);
    Some(text.trim_end_matches('\0').to_string())
}

/// 複合デバイスの子インターフェースに割り当てられたドライバー (サービス) 名
fn interface_driver(info: &DeviceInfo, interface: u8) -> Option<String> {
    let instance = info.instance_id().to_string_lossy();
    let prefix = reg_string(
        &format!("SYSTEM\\CurrentControlSet\\Enum\\{instance}"),
        "ParentIdPrefix",
    )?;
    let hardware_id = instance.rsplit_once('\\')?.0;
    reg_string(
        &format!(
            "SYSTEM\\CurrentControlSet\\Enum\\{hardware_id}&MI_{interface:02X}\\{prefix}&{interface:04X}"
        ),
        "Service",
    )
}

/// RTL2832U の IQ は常にインターフェース 0 から届く。それ以外の機器はベンダー定義クラスを優先する
fn stream_interface(info: &DeviceInfo) -> u8 {
    info.interfaces()
        .find(|i| i.class() == 0xff)
        .map_or(0, |i| i.interface_number())
}

fn device_driver(info: &DeviceInfo) -> Option<String> {
    match info.driver() {
        Some(d) if d.eq_ignore_ascii_case("usbccgp") => {
            interface_driver(info, stream_interface(info))
        }
        other => other.map(str::to_string),
    }
}

fn list_devices_json() -> String {
    let devices: Vec<_> = match nusb::list_devices() {
        Ok(it) => it
            .map(|d| {
                let driver = device_driver(&d);
                let winusb = driver
                    .as_deref()
                    .is_some_and(|name| name.eq_ignore_ascii_case("winusb"));
                serde_json::json!({
                    "id": d.instance_id().to_string_lossy(),
                    "vendor_id": d.vendor_id(),
                    "product_id": d.product_id(),
                    "product": d.product_string(),
                    "driver": driver,
                    "winusb": winusb,
                    "vendor_specific": d.interfaces().any(|i| i.class() == 0xff),
                })
            })
            .collect(),
        Err(_) => Vec::new(),
    };
    serde_json::Value::Array(devices).to_string()
}

fn open_device(id: &str) -> Result<serde_json::Value, String> {
    let info = nusb::list_devices()
        .map_err(|e| format!("USB デバイス一覧を取得できません: {e}"))?
        .find(|d| d.instance_id().to_string_lossy() == id)
        .ok_or("USB デバイスが見つかりません")?;
    let device = info
        .open()
        .map_err(|e| format!("USB デバイスを開けません: {e}"))?;
    let (number, bulk_in) = device
        .active_configuration()
        .map_err(|e| format!("USB 構成を読み取れません: {e}"))?
        .interface_alt_settings()
        .find_map(|alt| {
            alt.endpoints()
                .find(|ep| {
                    ep.transfer_type() == EndpointType::Bulk && ep.direction() == Direction::In
                })
                .map(|ep| (alt.interface_number(), ep.address()))
        })
        .ok_or("RTL2832U Bulk-IN エンドポイントが見つかりません")?;
    let interface = device.claim_interface(number).map_err(|e| {
        format!("USB インターフェースの占有に失敗しました。他の SDR アプリが使用中でないか確認してください: {e}")
    })?;

    // 列挙情報には製造者名が含まれないため、記述子から読む (Blog V4 判定に使う)
    let manufacturer = nusb_string(&device, 1);
    let product = info
        .product_string()
        .map(str::to_string)
        .or_else(|| nusb_string(&device, 2));

    static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);
    let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    lock(connections()).insert(
        handle,
        Arc::new(UsbConnection {
            interface,
            bulk_in,
            stream: Mutex::new(None),
        }),
    );
    Ok(serde_json::json!({
        "ok": true,
        "handle": handle,
        "manufacturer": manufacturer,
        "product": product,
    }))
}

/// RTL2832U の EEPROM は製造者名 = 1、製品名 = 2 で固定
fn nusb_string(device: &nusb::Device, index: u8) -> Option<String> {
    const US_ENGLISH: u16 = 0x0409;
    device
        .get_string_descriptor(index, US_ENGLISH, Duration::from_millis(300))
        .ok()
}

fn control_setup(request_type: i32, request: i32, value: i32, index: i32) -> Control {
    Control {
        control_type: match (request_type >> 5) & 3 {
            0 => ControlType::Standard,
            1 => ControlType::Class,
            _ => ControlType::Vendor,
        },
        recipient: match request_type & 0x1f {
            0 => Recipient::Device,
            1 => Recipient::Interface,
            2 => Recipient::Endpoint,
            _ => Recipient::Other,
        },
        request: request as u8,
        value: value as u16,
        index: index as u16,
    }
}

fn read_stream(conn: &UsbConnection, timeout: Duration) -> Result<Vec<u8>, i32> {
    let mut guard = lock(&conn.stream);
    let queue = guard.as_mut().ok_or(READ_ERROR)?;
    let done = block_on_timeout(queue.next_complete(), timeout).ok_or(READ_TIMEOUT)?;
    match done.status {
        Ok(()) => Ok(done.data),
        Err(TransferError::Stall) => {
            queue.clear_halt().map_err(|_| READ_ERROR)?;
            Ok(done.data)
        }
        Err(_) => Err(READ_ERROR),
    }
}

fn new_jstring(env: &mut JNIEnv, text: &str) -> jstring {
    env.new_string(text)
        .map(|s| s.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeUsbList(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let out = std::panic::catch_unwind(list_devices_json).unwrap_or_else(|_| "[]".into());
    new_jstring(&mut env, &out)
}

/// USB 機器の着脱があれば true。変化がなければ timeout まで待って false
#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeUsbWaitHotplug(
    _env: JNIEnv,
    _class: JClass,
    timeout_ms: jint,
) -> jboolean {
    static WATCH: Mutex<Option<nusb::hotplug::HotplugWatch>> = Mutex::new(None);
    let timeout = Duration::from_millis(timeout_ms.max(0) as u64);
    let changed = std::panic::catch_unwind(|| {
        let mut guard = lock(&WATCH);
        if guard.is_none() {
            *guard = nusb::watch_devices().ok();
        }
        let Some(watch) = guard.as_mut() else {
            thread::sleep(timeout);
            return false;
        };
        let next = std::future::poll_fn(|cx| {
            futures_core::Stream::poll_next(std::pin::Pin::new(&mut *watch), cx)
        });
        block_on_timeout(next, timeout).is_some()
    })
    .unwrap_or(false);
    changed as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeUsbOpen(
    mut env: JNIEnv,
    _class: JClass,
    id: JString,
) -> jstring {
    let id: String = env.get_string(&id).map(Into::into).unwrap_or_default();
    let out = std::panic::catch_unwind(|| open_device(&id))
        .unwrap_or_else(|_| Err("USB 初期化中に内部エラーが発生しました".into()))
        .unwrap_or_else(|e| serde_json::json!({ "ok": false, "error": e }));
    new_jstring(&mut env, &out.to_string())
}

/// 転送バイト数、失敗時は負値
#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeUsbControl(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    request_type: jint,
    request: jint,
    value: jint,
    index: jint,
    buffer: JByteArray,
    length: jint,
    timeout_ms: jint,
) -> jint {
    let Some(conn) = connection(handle) else {
        return -1;
    };
    let capacity = env.get_array_length(&buffer).unwrap_or(0);
    if length < 0 || length > capacity {
        return -1;
    }
    let setup = control_setup(request_type, request, value, index);
    let timeout = Duration::from_millis(timeout_ms.max(1) as u64);
    let mut data = vec![0i8; length as usize];
    if request_type & 0x80 != 0 {
        let mut bytes = vec![0u8; length as usize];
        match conn.interface.control_in_blocking(setup, &mut bytes, timeout) {
            Ok(n) => {
                let n = n.min(bytes.len());
                for (d, s) in data.iter_mut().zip(&bytes[..n]) {
                    *d = *s as i8;
                }
                if env.set_byte_array_region(&buffer, 0, &data[..n]).is_err() {
                    return -1;
                }
                n as jint
            }
            Err(_) => -1,
        }
    } else {
        if env.get_byte_array_region(&buffer, 0, &mut data).is_err() {
            return -1;
        }
        let bytes: Vec<u8> = data.iter().map(|b| *b as u8).collect();
        match conn.interface.control_out_blocking(setup, &bytes, timeout) {
            Ok(n) => n as jint,
            Err(_) => -1,
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeUsbStartStream(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packet_size: jint,
    queue_depth: jint,
) -> jboolean {
    let Some(conn) = connection(handle) else {
        return 0;
    };
    if packet_size <= 0 || queue_depth <= 0 {
        return 0;
    }
    let mut queue = conn.interface.bulk_in_queue(conn.bulk_in);
    for _ in 0..queue_depth {
        queue.submit(RequestBuffer::new(packet_size as usize));
    }
    *lock(&conn.stream) = Some(queue);
    1
}

/// 受信バイト数。-1 はタイムアウト、-2 は切断などの回復不能エラー
#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeUsbReadStream(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    buffer: JByteArray,
    timeout_ms: jint,
) -> jint {
    let Some(conn) = connection(handle) else {
        return READ_ERROR;
    };
    let data = match read_stream(&conn, Duration::from_millis(timeout_ms.max(1) as u64)) {
        Ok(data) => data,
        Err(code) => return code,
    };
    let capacity = env.get_array_length(&buffer).unwrap_or(0).max(0) as usize;
    let n = data.len().min(capacity);
    // SAFETY: u8 と i8 は同じレイアウトで、n は data の長さ以下
    let signed = unsafe { std::slice::from_raw_parts(data.as_ptr().cast::<i8>(), n) };
    let copied = env.set_byte_array_region(&buffer, 0, signed).is_ok();
    if let Some(queue) = lock(&conn.stream).as_mut() {
        // 受信バッファを再利用して次の転送を積む
        let size = data.capacity().max(1);
        queue.submit(RequestBuffer::reuse(data, size));
    }
    if copied {
        n as jint
    } else {
        READ_ERROR
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeUsbStopStream(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Some(conn) = connection(handle) {
        // Queue の破棄で未完了の転送はすべて取り消される
        lock(&conn.stream).take();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeUsbClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    lock(connections()).remove(&handle);
}

/// 実行状態は呼び出しスレッドに紐づくため、常に同じスレッドから呼ぶこと
#[no_mangle]
pub extern "system" fn Java_com_bandscope_sdr_desktop_WindowsHostNative_nativeSetKeepAwake(
    _env: JNIEnv,
    _class: JClass,
    system: jboolean,
    display: jboolean,
) {
    let mut flags = ES_CONTINUOUS;
    if system != 0 {
        flags |= ES_SYSTEM_REQUIRED;
    }
    if display != 0 {
        flags |= ES_DISPLAY_REQUIRED;
    }
    // SAFETY: フラグのみを受け取る Win32 API
    unsafe {
        SetThreadExecutionState(flags);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vendor_setup_matches_rtl2832u_requests() {
        for request_type in [0x40, 0xc0] {
            let setup = control_setup(request_type, 0, 0x2000, 0x0110);
            assert!(matches!(setup.control_type, ControlType::Vendor));
            assert!(matches!(setup.recipient, Recipient::Device));
            assert_eq!((setup.value, setup.index), (0x2000, 0x0110));
        }
    }

    #[test]
    fn block_on_timeout_returns_ready_and_expires() {
        assert_eq!(
            block_on_timeout(std::future::ready(7), Duration::ZERO),
            Some(7)
        );
        let pending = std::future::pending::<()>();
        assert_eq!(block_on_timeout(pending, Duration::from_millis(20)), None);
    }

    #[test]
    fn device_list_is_valid_json() {
        let parsed: serde_json::Value = serde_json::from_str(&list_devices_json()).unwrap();
        assert!(parsed.is_array());
    }
}
