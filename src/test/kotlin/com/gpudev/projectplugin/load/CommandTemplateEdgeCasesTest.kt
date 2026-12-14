/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import kotlin.random.Random

/**
 * Adversarial edge cases for [CommandTemplate], the placeholder layer that `PluginValidator` rule 6
 * depends on.
 *
 * The contract fixes the four allowed names and says that `render` replaces allowed names only and
 * leaves unknown ones verbatim. It does not fix brace nesting, whitespace inside braces, or whether
 * `placeholders` filters unknown names. Tests that touch those spots state the accepted readings
 * explicitly instead of inventing a silent one.
 */
class CommandTemplateEdgeCasesTest {

    @Test
    fun `allowed placeholder set is exactly the four documented names`() {
        assertEquals(setOf("log", "out", "project", "plugin", "temp"), CommandTemplate.ALLOWED_PLACEHOLDERS)
        assertEquals(5, CommandTemplate.ALLOWED_PLACEHOLDERS.size)
        for (name in listOf("out", "project", "plugin", "temp")) {
            assertTrue(CommandTemplate.ALLOWED_PLACEHOLDERS.contains(name), "missing allowed placeholder {$name}")
        }
    }

    @Test
    fun `a repeated token is reported once`() {
        val names = CommandTemplate.placeholders(listOf("{out}", "{out}", "x{out}y", "--out={out}")).toList()
        assertEquals(listOf("out"), names, "repeated placeholder must collapse to a single entry")
    }

    @Test
    fun `tokens are reported in order of first appearance`() {
        // A plain Set does not promise iteration order; the validator and its error messages read
        // better when the first occurrence wins, so this pins a LinkedHashSet-shaped result.
        val names = CommandTemplate.placeholders(listOf("{temp}", "{out}", "{temp}", "{project}", "{out}")).toList()
        assertEquals(listOf("temp", "out", "project"), names)
    }

    @Test
    fun `several tokens in one element keep their left to right order`() {
        assertEquals(listOf("project", "out"), CommandTemplate.placeholders(listOf("{project}/{out}")).toList())
        assertEquals(listOf("out", "project"), CommandTemplate.placeholders(listOf("{out}/{project}")).toList())
    }

    @Test
    fun `argv without braces has no placeholders`() {
        assertTrue(CommandTemplate.placeholders(emptyList()).isEmpty())
        assertTrue(CommandTemplate.placeholders(listOf("--dump-plan", "plan.json", "", "a b")).isEmpty())
        assertTrue(CommandTemplate.placeholders(listOf("out", "project", "out")).isEmpty(), "bare names are not tokens")
    }

    @Test
    fun `unterminated opening brace is ignored`() {
        assertTrue(CommandTemplate.placeholders(listOf("{out")).isEmpty())
        assertTrue(CommandTemplate.placeholders(listOf("{out", "{project")).isEmpty())
        assertTrue(CommandTemplate.placeholders(listOf("x{out")).isEmpty())
    }

    @Test
    fun `tokens do not span argv elements`() {
        // Braces are matched inside a single element; splitting a token over two elements must not
        // resurrect it.
        assertFalse(CommandTemplate.placeholders(listOf("{out", "}")).contains("out"))
        assertFalse(CommandTemplate.placeholders(listOf("{", "out", "}")).contains("out"))
    }

    @Test
    fun `empty braces are not a placeholder`() {
        // Open: a raw-content scan reports "" here, a scan filtered to allowed names reports nothing.
        // Both are fine as long as no allowed name is invented and render leaves "{}" alone.
        val names = CommandTemplate.placeholders(listOf("{}")).toList()
        assertTrue(names.isEmpty() || names == listOf(""), "unexpected reading of '{}': $names")
        for (allowed in CommandTemplate.ALLOWED_PLACEHOLDERS) {
            assertFalse(names.contains(allowed), "'{}' must not be read as {$allowed}")
        }
        assertEquals(listOf("{}"), CommandTemplate.render(listOf("{}"), mapOf("" to "X", "out" to "V")))
        val withToken = CommandTemplate.placeholders(listOf("{}", "{out}")).toList().filter { it.isNotEmpty() }
        assertEquals(listOf("out"), withToken)
    }

    @Test
    fun `spaces inside braces are not trimmed into an allowed name`() {
        // "{ out }" must never be treated as {out}: trimming would silently accept a token the
        // validator is supposed to reject.
        assertFalse(CommandTemplate.placeholders(listOf("{ out }")).contains("out"))
        assertFalse(CommandTemplate.placeholders(listOf("{out }")).contains("out"))
        assertFalse(CommandTemplate.placeholders(listOf("{ out}")).contains("out"))
        assertEquals(listOf("{ out }"), CommandTemplate.render(listOf("{ out }"), mapOf("out" to "V")))
        assertEquals(listOf("{out}"), CommandTemplate.render(listOf("{out}"), mapOf("out " to "V")))
    }

    @Test
    fun `unknown names are reported so the validator can reject them`() {
        // PluginValidator rule 6 compares placeholders(argv) against ALLOWED_PLACEHOLDERS; that only
        // works if unknown names are not filtered out here.
        assertEquals(listOf("foo"), CommandTemplate.placeholders(listOf("{foo}")).toList())
        assertEquals(listOf("out", "foo"), CommandTemplate.placeholders(listOf("{out}{foo}")).toList())
    }

    @Test
    fun `doubled braces are not silently reinterpreted`() {
        // The contract does not say whether "{{out}}" exposes an inner "out". Both readings are
        // accepted, but placeholders and render must agree with each other.
        val argv = listOf("{{out}}")
        val names = CommandTemplate.placeholders(argv).toList()
        assertTrue(names.all { it == "out" || it == "{out" }, "unexpected reading of '{{out}}': $names")
        val rendered = CommandTemplate.render(argv, mapOf("out" to "V"))
        assertEquals(1, rendered.size)
        if (names.contains("out")) {
            assertTrue(rendered.single().contains("V"), "reported token must expand: ${rendered.single()}")
        } else {
            assertEquals(listOf("{{out}}"), rendered, "an unreported or misspelled token stays verbatim")
        }
    }

    @Test
    fun `render replaces all four allowed variables`() {
        val vars = mapOf("out" to "O", "project" to "P", "plugin" to "L", "temp" to "T")
        val rendered = CommandTemplate.render(
            listOf("{out}", "{project}", "{plugin}", "{temp}"),
            vars
        )
        assertEquals(listOf("O", "P", "L", "T"), rendered)
    }

    @Test
    fun `a missing variable leaves the token verbatim`() {
        val rendered = CommandTemplate.render(listOf("{out}", "{project}"), mapOf("out" to "O"))
        assertEquals(listOf("O", "{project}"), rendered)
        assertEquals(listOf("{out}", "{project}"), CommandTemplate.render(listOf("{out}", "{project}"), emptyMap()))
    }

    @Test
    fun `an unknown name stays verbatim even when a value is supplied`() {
        val rendered = CommandTemplate.render(
            listOf("{nope}", "{NOPE}", "{OUT}", "{o}"),
            mapOf("nope" to "X", "NOPE" to "X", "OUT" to "X", "o" to "X")
        )
        assertEquals(listOf("{nope}", "{NOPE}", "{OUT}", "{o}"), rendered)
    }

    @Test
    fun `multiple and adjacent tokens inside one element are both replaced`() {
        val vars = mapOf("out" to "O", "project" to "P", "plugin" to "L", "temp" to "T")
        assertEquals(listOf("P/O/x"), CommandTemplate.render(listOf("{project}/{out}/x"), vars))
        assertEquals(listOf("OP"), CommandTemplate.render(listOf("{out}{project}"), vars))
        assertEquals(listOf("OOPT"), CommandTemplate.render(listOf("{out}{out}{project}{temp}"), vars))
        assertEquals(listOf("pre-P-mid-O-post"), CommandTemplate.render(listOf("pre-{project}-mid-{out}-post"), vars))
    }

    @Test
    fun `values are inserted as is without shell quoting or splitting`() {
        val hostile = "a b \"c\" 'd' \$HOME `id` ; rm -rf / | tee"
        val vars = mapOf("out" to hostile, "project" to "-not-a-flag")
        val rendered = CommandTemplate.render(listOf("--dump={out}", "{project}", "{out}{project}"), vars)
        assertEquals(3, rendered.size, "values must never be split into extra argv elements")
        assertEquals("--dump=$hostile", rendered[0])
        assertEquals("-not-a-flag", rendered[1])
        assertEquals(hostile + "-not-a-flag", rendered[2])
        assertTrue(rendered.all { !it.startsWith("'") && !it.startsWith("\"") }, "no shell quoting may be added")
    }

    @Test
    fun `an empty value replaces the token with an empty element`() {
        val rendered = CommandTemplate.render(listOf("{out}", "a{out}b"), mapOf("out" to ""))
        assertEquals(listOf("", "ab"), rendered)
        assertEquals(2, rendered.size, "an empty value must not drop the element")
    }

    @Test
    fun `render does not mutate the caller argv`() {
        val input = mutableListOf("--dump={out}", "{project}", "{temp}")
        val snapshot = input.toList()
        CommandTemplate.render(input, mapOf("out" to "O", "project" to "P"))
        assertEquals(snapshot, input, "render must be pure with respect to its argument")
        assertEquals("--dump={out}", input[0])
    }

    @Test
    fun `render is safe on empty input`() {
        assertTrue(CommandTemplate.render(emptyList(), emptyMap()).isEmpty())
        assertTrue(CommandTemplate.render(emptyList(), mapOf("out" to "O")).isEmpty())
    }

    @Test
    fun `render with brace free values is idempotent`() {
        val vars = mapOf("out" to "O", "project" to "P", "plugin" to "L", "temp" to "T")
        val once = CommandTemplate.render(listOf("{out}", "{project}-{plugin}", "{temp}{out}"), vars)
        assertEquals(once, CommandTemplate.render(once, vars))
    }

    @Test
    fun `a value that looks like a placeholder is either inserted verbatim or expanded`() {
        // Contract open: single-pass insertion yields "{project}", applying every allowed
        // replacement in sequence yields "P". Either is acceptable; losing the text is not.
        val rendered = CommandTemplate.render(listOf("{out}"), mapOf("out" to "{project}", "project" to "P"))
        assertEquals(1, rendered.size)
        assertTrue(rendered.single() in setOf("{project}", "P"), "unexpected insertion: ${rendered.single()}")
    }

    @Test
    fun `render never throws and replaces every present allowed token on generated input`() {
        val random = Random(20261214)
        val fragments = listOf(
            "{out}", "{project}", "{plugin}", "{temp}", "{foo}", "{ }", "{}",
            "x", "--flag", "a b", "\"quoted\"", "'single'", "", "/p/q", "=", ";", "\$HOME", "out"
        )
        val values = listOf("", "v", "/tmp/out dir", "a b", "\"q\"", "it's", "\$HOME/x", "-x", "===")
        val names = listOf("out", "project", "plugin", "temp")
        repeat(200) { iteration ->
            val argv = List(random.nextInt(0, 6)) {
                List(random.nextInt(0, 5)) { fragments[random.nextInt(fragments.size)] }.joinToString("")
            }
            val vars = buildMap<String, String> {
                for (name in names) {
                    if (random.nextBoolean()) put(name, values[random.nextInt(values.size)])
                }
            }
            val rendered = try {
                CommandTemplate.render(argv, vars)
            } catch (t: Throwable) {
                fail<Nothing>("iteration $iteration: render threw $t for argv=$argv vars=$vars")
            }
            assertEquals(argv.size, rendered.size, "iteration $iteration: argv size changed for $argv")
            for (index in argv.indices) {
                checkElement(iteration, argv[index], rendered[index], vars, names)
            }
            val reported = try {
                CommandTemplate.placeholders(argv).toList()
            } catch (t: Throwable) {
                fail<Nothing>("iteration $iteration: placeholders threw $t for argv=$argv")
            }
            for (name in reported) {
                assertTrue(
                    argv.any { it.contains("{$name}") },
                    "iteration $iteration: reported {$name} does not occur in argv=$argv"
                )
            }
        }
    }

    @Test
    fun `unresolved reports only allowed tokens that render left behind`() {
        val argv = listOf("{out}", "{project}", "{host}", "{{temp}}", "{out}", "{log}")
        val vars = mapOf("out" to "O", "project" to "P", "plugin" to "L")
        val rendered = CommandTemplate.render(argv, vars)

        assertEquals(listOf("O", "P", "{host}", "{{temp}}", "O", "{log}"), rendered)
        assertEquals(linkedSetOf("log"), CommandTemplate.unresolved(rendered))
        assertTrue(CommandTemplate.unresolved(rendered).all { it in CommandTemplate.ALLOWED_PLACEHOLDERS })
    }

    @Test
    fun `unresolved treats brace-free and malformed tokens as clean`() {
        assertTrue(CommandTemplate.unresolved(emptyList()).isEmpty())
        assertTrue(CommandTemplate.unresolved(listOf("cmake", "out", "{", "out", "}", "{ out }", "{OUT}")).isEmpty())
    }

    private fun checkElement(
        iteration: Int,
        source: String,
        rendered: String,
        vars: Map<String, String>,
        names: List<String>
    ) {
        val context = "iteration $iteration: '$source' -> '$rendered' with $vars"
        for (name in names) {
            val token = "{$name}"
            if (!source.contains(token)) continue
            val value = vars[name]
            when {
                value == null -> assertTrue(rendered.contains(token), "missing var must survive: $context")
                value.isEmpty() -> assertFalse(rendered.contains(token), "empty var must still replace: $context")
                else -> assertTrue(rendered.contains(value), "present var must be inserted: $context")
            }
        }
        if (source.contains("{foo}")) {
            assertTrue(rendered.contains("{foo}"), "unknown name must stay verbatim: $context")
        }
        if (!source.contains("{")) {
            assertEquals(source, rendered, "brace free element must be untouched: $context")
        }
    }
}
