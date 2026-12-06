package com.mcmobile.server.ui.files

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Tune
import androidx.compose.ui.graphics.vector.ImageVector

/** 类型图标：和 [FileKind.label] 一起组成卡片左侧的圆标 */
internal fun fileIcon(kind: FileKind): ImageVector = when (kind) {
    FileKind.FOLDER -> Icons.Default.Folder
    FileKind.MOD -> Icons.Default.Extension
    FileKind.CONFIG -> Icons.Default.Tune
    FileKind.TEXT -> Icons.Default.Description
    FileKind.ARCHIVE -> Icons.Default.FolderZip
    FileKind.IMAGE -> Icons.Default.Image
    FileKind.LOG -> Icons.AutoMirrored.Filled.ReceiptLong
    FileKind.OTHER -> Icons.AutoMirrored.Filled.InsertDriveFile
}
