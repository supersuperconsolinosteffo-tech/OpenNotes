package com.opennotes.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTemplatesTest {
    @Test
    fun allBuiltInTemplatesHaveUniqueIdsAndDisplayMetadata() {
        val templates = PageTemplates.all
        assertEquals(32, templates.size)
        assertEquals(templates.size, templates.map { it.id }.distinct().size)
        assertTrue(templates.all { it.id.isNotBlank() && it.name.isNotBlank() && it.subtitle.isNotBlank() })
        assertTrue(templates.map { it.category }.containsAll(listOf("Basics", "Study", "Planning", "Creative")))
    }

    @Test
    fun everyTemplateHasAStableLabelAndCategoryWithSafeFallbacks() {
        PageTemplates.all.forEach { template ->
            assertEquals(template.name, PageTemplates.label(template.id))
            assertEquals(template.category, PageTemplates.categoryOf(template.id))
        }
        assertNotNull(PageTemplates.label("unknown-template"))
        assertFalse(PageTemplates.categoryOf("unknown-template").isBlank())
    }
}
