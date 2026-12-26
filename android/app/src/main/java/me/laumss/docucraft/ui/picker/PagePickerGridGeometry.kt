package me.laumss.docucraft.ui.picker

/** Reserve the full cell interior so each page can fit at its own aspect ratio. */
data class PagePickerGridGeometry(val cellWidth: Int, val thumbnailWidth: Int, val thumbnailHeight: Int, val cellHeight: Int) {
    companion object {
        fun fit(width: Int, height: Int, columns: Int, rows: Int, inset: Int, footerHeight: Int, bottomInset: Int = inset, topInset: Int = inset): PagePickerGridGeometry {
            val cellWidth = (width / columns.coerceAtLeast(1)).coerceAtLeast(1)
            val chrome = topInset + bottomInset + footerHeight
            val previewWidth = (cellWidth - inset * 2).coerceAtLeast(1)
            val previewHeight = (height / rows.coerceAtLeast(1) - chrome).coerceAtLeast(1)
            return PagePickerGridGeometry(cellWidth, previewWidth, previewHeight, previewHeight + chrome)
        }
    }
}
