/*
 * Copyright (c) 2026 Process Builders Initiative
 * Ported from pbinitiative/zenbpm-vanillabp-adapter, see NOTICE.
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.client.api

/**
 * One page of a list.
 *
 * @property items the items of this page. Where the engine has several partitions, each adds a page of its own, so there may be more
 *   than the size that was asked for.
 * @property totalCount how many items the whole list has
 * @property last whether no page follows. Nothing else tells: neither [items] nor [totalCount] does with several partitions.
 */
data class Page<T>(val items: List<T>, val totalCount: Long, val last: Boolean)

/** The items of all pages. A page is read when the sequence gets to it. */
fun <T> everyPage(read: (page: Int) -> Page<T>): Sequence<T> = sequence {
  var number = 1
  do {
    val page = read(number++)
    yieldAll(page.items)
  } while (!page.last)
}
