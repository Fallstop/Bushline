package nz.bushline.app.panels

import org.junit.Assert.assertEquals
import org.junit.Test

class NoticesTextTest {
    @Test fun splitsParagraphsAndFlattensMarkdownLinks() {
        val text = "### [earcut.hpp](https://github.com/mapbox/earcut.hpp) by Mapbox\n\nURL: [https://a.example](https://a.example)\n  \nLast"
        assertEquals(
            listOf("### earcut.hpp (https://github.com/mapbox/earcut.hpp) by Mapbox", "URL: https://a.example", "Last"),
            readable(text),
        )
    }

    @Test fun reflowsWrappedLinesButKeepsShortLinesListItemsAndDropsRules() {
        val wrapped = "Redistribution and use in source and binary forms, with or without"
        val text = "$wrapped\nmodification.\n* Redistributions of source code must retain the above copyright\n  notice.\n" +
            "URL: [https://x.example/a/long/path/that/is/long](https://x.example/a/long/path/that/is/long)\nLicense: MIT\n\n==========\n\nEnd"
        assertEquals(
            listOf("$wrapped modification.\n* Redistributions of source code must retain the above copyright notice.\nURL: https://x.example/a/long/path/that/is/long\nLicense: MIT", "End"),
            readable(text),
        )
    }
}
