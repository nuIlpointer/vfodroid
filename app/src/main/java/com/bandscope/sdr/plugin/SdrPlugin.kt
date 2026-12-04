package com.bandscope.sdr.plugin

interface SdrPlugin {
    val id: String
    val name: String
    val shortLabel: String
    val description: String
    val defaultCenterHz: Long
    val defaultSampleRateHz: Int
}

object PluginRegistry {
    val plugins: List<SdrPlugin> = listOf(
        JrDigitalTrainRadioPlugin,
    )
}

object JrDigitalTrainRadioPlugin : SdrPlugin {
    override val id: String = "jr_digital_train_radio"
    override val name: String = "JR 在来線デジタル列車無線デコーダ"
    override val shortLabel: String = "JR-D"
    override val description: String =
        "22波同時 π/4-DQPSK 復調・RL-CELP 音声合成・制御データ/運行状況解析"
    override val defaultCenterHz: Long = 352_603_125L
    override val defaultSampleRateHz: Int = 240_000
}
