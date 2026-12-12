/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.quality

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guards the plugin descriptor against stale class references.
 *
 * A package move (for example the `languages.spirv.actions` relocation) otherwise only shows
 * up at IDE start, where the platform drops the extension instead of failing the build.
 * Parsing the XML directly keeps this deterministic and fast, with no IntelliJ runtime.
 */
class PluginXmlFqnTest {

    @Test
    fun `every com gpudev class reference in plugin xml resolves`() {
        val descriptor = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/resources/META-INF/plugin.xml"))

        val references = mutableSetOf<String>()
        val elements = descriptor.getElementsByTagName("*")
        for (index in 0 until elements.length) {
            val element = elements.item(index) as Element
            val attributes = element.attributes
            for (attributeIndex in 0 until attributes.length) {
                val attribute = attributes.item(attributeIndex)
                val value = attribute.nodeValue?.trim().orEmpty()
                // `id` values are extension/settings identifiers, not class names.
                if (value.startsWith("com.gpudev.") && attribute.nodeName != "id") {
                    references += value
                }
            }
        }

        assertTrue(references.isNotEmpty(), "no com.gpudev.* class references found in plugin.xml")

        val unresolved = references
            .filter { fqn -> runCatching { Class.forName(fqn, false, javaClass.classLoader) }.isFailure }
            .sorted()

        assertTrue(
            unresolved.isEmpty(),
            "plugin.xml references classes that no longer resolve (moved or renamed?):\n" +
                unresolved.joinToString("\n")
        )
    }
}
