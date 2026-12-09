/*
 * Montegram — based on exteraGram (https://github.com/exteraSquad/exteraGram) and AyuGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.cdsoftware.ultimate.ui

/** Quick bulk choices used across Montegram: 10, 50, 100, 200, 500 or all (0). */
internal val COUNT_CHOICES = intArrayOf(10, 50, 100, 200, 500, 0)

internal fun countLabel(n: Int): String = if (n <= 0) "Tamamı" else n.toString()
