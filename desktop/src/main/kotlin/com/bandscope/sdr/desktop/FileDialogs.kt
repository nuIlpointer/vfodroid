package com.bandscope.sdr.desktop

import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser

internal object FileDialogs {
    fun open(owner: Frame, title: String, pattern: String): File? {
        val dialog = FileDialog(owner, title, FileDialog.LOAD).apply {
            file = pattern
            isVisible = true
        }
        return dialog.files.firstOrNull()
    }

    fun save(owner: Frame, title: String, suggestedName: String): File? {
        val dialog = FileDialog(owner, title, FileDialog.SAVE).apply {
            file = suggestedName
            isVisible = true
        }
        val picked = dialog.files.firstOrNull() ?: return null
        val ext = suggestedName.substringAfterLast('.')
        return if (picked.extension.isEmpty()) File(picked.path + ".$ext") else picked
    }

    fun folder(owner: Frame, title: String, current: File?): File? {
        val chooser = JFileChooser(current?.takeIf { it.isDirectory }).apply {
            dialogTitle = title
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        }
        val accepted = chooser.showDialog(owner, "このフォルダに保存") == JFileChooser.APPROVE_OPTION
        return chooser.selectedFile?.takeIf { accepted }?.absoluteFile
    }
}
