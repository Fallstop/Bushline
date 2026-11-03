package nz.bushline.app.notices

import org.junit.Assert.assertEquals
import org.junit.Test

class NoticesTest {
    private val json = """
        {"libraries":[
          {"uniqueId":"org.maplibre.gl:android-sdk","artifactVersion":"13.7.1","name":"MapLibre Android","licenses":["BSD-2-Clause"]},
          {"uniqueId":"com.squareup.okhttp3:okhttp","artifactVersion":"4.12.0","name":"okhttp","licenses":["Apache-2.0"]},
          {"uniqueId":"androidx.core:core","artifactVersion":"1.19.1","name":"Core","licenses":["Apache-2.0"]},
          {"uniqueId":"x:unnamed","licenses":[]}
        ],
        "licenses":{
          "Apache-2.0":{"name":"Apache License 2.0","content":"Apache License\nVersion 2.0"},
          "BSD-2-Clause":{"name":"BSD 2-Clause","content":"Copyright (c) <<var;name=copyright;original= <year> <owner>;match=.+>> All rights reserved.<<beginOptional>> extra<<endOptional>>"}
        }}
    """.trimIndent()

    @Test fun parsesLibrariesSortedByName() {
        val n = Notices.parse(json)
        assertEquals(listOf("Core", "MapLibre Android", "okhttp", "x:unnamed"), n.libraries.map { it.name })
        assertEquals("", n.libraries.last().version)
    }

    @Test fun groupsByLicenceMostUsedFirst() {
        val groups = Notices.parse(json).byLicence()
        assertEquals(listOf("Apache License 2.0", "BSD 2-Clause"), groups.map { it.first.name })
        assertEquals(listOf("Core", "okhttp"), groups.first().second.map { it.name })
    }

    @Test fun showsSpdxTemplateTextAsWritten() {
        val bsd = Notices.parse(json).licences.getValue("BSD-2-Clause").text
        assertEquals("Copyright (c) <year> <owner> All rights reserved. extra", bsd)
    }
}
