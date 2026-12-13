/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.ui

import javax.swing.table.AbstractTableModel

/**
 * Swing table model over a snapshot plus a free-text query.
 *
 * Every "list with a search field" repeats the same three mistakes: the view index is used against
 * the unfiltered snapshot, a re-filter fires per-row events instead of one data change, and a
 * domain toggle silently keeps stale rows. This base owns the row bookkeeping — the subpackage the
 * list shows is always [visibleRows], and an index from the `JTable` can only be resolved through
 * [itemAt] into that same list.
 *
 * The domain keeps what only it knows: the matching rule ([matches]) and the column rendering.
 */
internal abstract class FilterableTableModel<T>(private val items: List<T>) : AbstractTableModel() {

    private var query: String = ""
    private var rows: List<T> = items

    /** Rows the table currently shows, in display order. */
    protected val visibleRows: List<T> get() = rows

    /** Whether [item] survives [query]; domain-specific toggles (for example "GPU only") go here. */
    protected abstract fun matches(item: T, query: String): Boolean

    /** Replaces the query and re-filters; a repeated query keeps the current rows untouched. */
    fun setQuery(value: String) {
        if (value == query) return
        query = value
        refresh()
    }

    /** Item behind a view row, or `null` when the row index is out of range. */
    fun itemAt(row: Int): T? = rows.getOrNull(row)

    /** Re-applies the filter after a toggle changed or a new snapshot arrived. */
    protected fun refresh() {
        rows = items.filter { matches(it, query) }
        fireTableDataChanged()
    }

    override fun getRowCount(): Int = rows.size
}
