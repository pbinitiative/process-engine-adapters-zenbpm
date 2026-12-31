/*
 * Copyright (c) 2026 Process Builders Initiative
 * SPDX-License-Identifier: Apache-2.0
 */
package org.pbinitiative.zenbpm.processengineapi.adapter.conventions

/** What the checks need of a page in Markdown. A line in a code block is no heading, no table and no prose. */
internal class MarkdownPage private constructor(private val lines: List<Line>) {

  private class Line(val text: String, val code: Boolean)

  constructor(text: String) : this(read(text))

  /** The page without its code blocks. */
  val prose: List<String> = lines.filterNot { it.code }.map { it.text }

  /** Each code block with the language behind its fence, and with the file whose name stands on a line of its own right in front of it. */
  val codeBlocks: List<CodeBlock>
    get() = buildList {
      var before = ""
      var open: MutableList<String>? = null
      lines.forEach { line ->
        val block = open
        if (!line.code) before = line.text.ifBlank { before }
        else if (block == null) open = mutableListOf(line.text)
        else if (line.text.trim() == FENCE) {
          add(CodeBlock(block.first().trim().removePrefix(FENCE), FILE.matchEntire(before)?.groupValues?.get(1), block.drop(1).joinToString("") { "$it\n" }))
          open = null
          before = ""
        } else block.add(line.text)
      }
    }

  class CodeBlock(val language: String, val file: String?, val content: String)

  /** What stands under a heading, up to the next one of its level or a higher one. */
  fun section(title: String): MarkdownPage {
    val begin = lines.indexOfFirst { !it.code && HEADING.matchEntire(it.text)?.groupValues?.get(2) == title }
    check(begin >= 0) { "There is no section '$title'." }
    val level = level(lines[begin])
    return MarkdownPage(listOf(lines[begin]) + lines.drop(begin + 1).takeWhile { level(it) == 0 || level(it) > level })
  }

  /** The rows of the one table whose first column has this title, without its head. */
  fun table(firstColumn: String): List<List<String>> {
    val heads = prose.indices.filter { cells(prose[it]).firstOrNull() == firstColumn }
    check(heads.size == 1) { "There are ${heads.size} tables that begin with the column '$firstColumn'." }
    return prose.drop(heads.single() + 2).takeWhile { it.startsWith("|") }.map(::cells)
  }

  /** What a link behind `#` can name, by the rule of GitHub. One that is there twice leads to the first of two headings. */
  val anchors: List<String>
    get() = prose.mapNotNull { HEADING.matchEntire(it)?.groupValues?.get(2) }
      .map { it.lowercase().replace(Regex("""[^\p{L}\p{N}\s_-]"""), "").replace(' ', '-') }

  /** The targets of all links, in the text and in the definitions `[name]: target`. A name nobody defined is its own target, and so leads nowhere. */
  val links: List<String>
    get() {
      val definitions = prose.mapNotNull { DEFINITION.matchEntire(it) }.associate { it.groupValues[1] to it.groupValues[2] }
      val text = prose.filterNot { DEFINITION.matches(it) }.joinToString("\n").replace(CODE, "")
      return definitions.values + LINK.findAll(text).map { it.groupValues[1] } + REFERENCE.findAll(text).map { it.groupValues[1] }.filter { it !in definitions }
    }

  private fun level(line: Line) = if (line.code) 0 else HEADING.matchEntire(line.text)?.groupValues?.get(1)?.length ?: 0

  private companion object {
    const val FENCE = "```"
    val FILE = Regex("""`(\S+)`:""")
    val HEADING = Regex("""(#{1,6}) (.+)""")
    val DEFINITION = Regex("""\[([^]]+)]: (\S+)""")
    val LINK = Regex("""]\(([^)\s]+)\)""")
    val REFERENCE = Regex("""]\[([^]]+)]""")
    val CODE = Regex("`[^`]*`")

    fun read(text: String): List<Line> {
      var inside = false
      return text.lines().map { line ->
        val fence = line.trim().startsWith(FENCE)
        Line(line, inside || fence).also { if (fence) inside = !inside }
      }
    }

    fun cells(line: String): List<String> = if (line.startsWith("|")) line.trim().removeSurrounding("|").split("|").map { it.trim() } else emptyList()
  }
}
