package nz.bushline.shared.gpx

/**
 * Hand-written GPX in the shapes real apps export, around real NZ tracks. Coordinates are close
 * to the tracks but not survey data.
 */
object GpxSamples {
    /** A Garmin device track: prefixed extension namespaces, heart rate, two segments, a waypoint with a symbol. */
    val GARMIN = """<?xml version="1.0" encoding="UTF-8" standalone="no" ?>
<gpx xmlns="http://www.topografix.com/GPX/1/1" xmlns:gpxx="http://www.garmin.com/xmlschemas/GpxExtensions/v3"
  xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1" creator="eTrex 32x" version="1.1"
  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
  xsi:schemaLocation="http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd">
  <metadata>
    <link href="http://www.garmin.com"><text>Garmin International</text></link>
    <time>2026-02-14T19:02:11Z</time>
  </metadata>
  <wpt lat="-44.7253" lon="168.1712">
    <ele>1001.5</ele>
    <time>2026-02-14T21:40:03Z</time>
    <name>Routeburn Falls Hut</name>
    <cmt>Hut</cmt>
    <sym>Lodging</sym>
    <extensions><gpxx:WaypointExtension><gpxx:DisplayMode>SymbolAndName</gpxx:DisplayMode></gpxx:WaypointExtension></extensions>
  </wpt>
  <trk>
    <name>Routeburn day 1</name>
    <extensions><gpxx:TrackExtension><gpxx:DisplayColor>Cyan</gpxx:DisplayColor></gpxx:TrackExtension></extensions>
    <trkseg>
      <trkpt lat="-44.7192610" lon="168.2759430"><ele>457.21</ele><time>2026-02-14T19:02:11Z</time>
        <extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>96</gpxtpx:hr><gpxtpx:cad>0</gpxtpx:cad></gpxtpx:TrackPointExtension></extensions></trkpt>
      <trkpt lat="-44.7201380" lon="168.2701120"><ele>470.02</ele><time>2026-02-14T19:09:40Z</time>
        <extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>118</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions></trkpt>
      <trkpt lat="-44.7214550" lon="168.2588760"><ele>512.88</ele><time>2026-02-14T19:31:02Z</time></trkpt>
    </trkseg>
    <trkseg>
      <trkpt lat="-44.7231090" lon="168.2190040"><ele>705.40</ele><time>2026-02-14T20:48:55Z</time></trkpt>
      <trkpt lat="-44.7246470" lon="168.1890610"><ele>880.13</ele><time>2026-02-14T21:21:30Z</time></trkpt>
      <trkpt lat="-44.7253210" lon="168.1714060"><ele>1001.62</ele><time>2026-02-14T21:39:48Z</time></trkpt>
    </trkseg>
  </trk>
</gpx>
"""

    /** A Strava activity export: one timed segment, seven-decimal coordinates, an activity type. */
    val STRAVA = """<?xml version="1.0" encoding="UTF-8"?>
<gpx creator="StravaGPX Android" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xsi:schemaLocation="http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd" version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
 <metadata>
  <time>2026-01-03T18:45:12Z</time>
 </metadata>
 <trk>
  <name>Tongariro Alpine Crossing</name>
  <type>hiking</type>
  <trkseg>
   <trkpt lat="-39.1258341" lon="175.6519874">
    <ele>1121.4</ele>
    <time>2026-01-03T18:45:12Z</time>
   </trkpt>
   <trkpt lat="-39.1311427" lon="175.6472308">
    <ele>1189.0</ele>
    <time>2026-01-03T19:05:40Z</time>
   </trkpt>
   <trkpt lat="-39.1402266" lon="175.6386951">
    <ele>1580.2</ele>
    <time>2026-01-03T20:12:03Z</time>
   </trkpt>
   <trkpt lat="-39.1429893" lon="175.6553370">
    <ele>1868.6</ele>
    <time>2026-01-03T21:20:44Z</time>
   </trkpt>
   <trkpt lat="-39.1295401" lon="175.6710245">
    <ele>1603.9</ele>
    <time>2026-01-03T22:31:09Z</time>
   </trkpt>
  </trkseg>
 </trk>
</gpx>
"""

    /** A planned route as gpx.studio writes it in GPX 1.0: route points only, no times, no heights. */
    val ROUTE_ONLY = """<?xml version="1.0"?>
<gpx version="1.0" creator="gpx.studio" xmlns="http://www.topografix.com/GPX/1/0">
  <name>Abel Tasman: Marahau to Anchorage</name>
  <time>2026-03-01T00:00:00Z</time>
  <rte>
    <name>Marahau to Anchorage</name>
    <desc>Coast Track, northbound</desc>
    <rtept lat="-41.0012" lon="173.0103"><name>Marahau</name></rtept>
    <rtept lat="-40.9853" lon="173.0187"/>
    <rtept lat="-40.9668" lon="173.0420"/>
    <rtept lat="-40.9531" lon="173.0526"><name>Anchorage</name></rtept>
  </rte>
</gpx>
"""

    /** Gaia-style waypoints only: CDATA with HTML, entities, macrons, one without a name. */
    val WAYPOINTS_ONLY = """<?xml version="1.0" encoding="UTF-8"?>
<gpx xmlns="http://www.topografix.com/GPX/1/1" version="1.1" creator="GaiaGPS">
  <metadata><name>Kahurangi huts</name></metadata>
  <wpt lat="-41.1882" lon="172.4371">
    <ele>1050</ele>
    <name>Perry Saddle Hut</name>
    <desc><![CDATA[<p>28 bunks &amp; a gas cooker</p>]]></desc>
    <sym>building</sym>
  </wpt>
  <wpt lat="-41.0983" lon="172.3528">
    <name>Gouland Downs Hut &#8211; &quot;historic&quot;</name>
    <desc>Wētā &amp; cave formations nearby</desc>
  </wpt>
  <wpt lat="-41.0524" lon="172.2251"><ele>  </ele></wpt>
</gpx>
"""

    /** Prefixed GPX elements, as some converters write them. */
    val PREFIXED = """<?xml version="1.0" encoding="UTF-8"?>
<g:gpx xmlns:g="http://www.topografix.com/GPX/1/1" version="1.1" creator="converter">
  <g:trk><g:name>Prefixed</g:name><g:trkseg>
    <g:trkpt lat="-41.29" lon="174.78"/><g:trkpt lat="-41.30" lon="174.79"/>
  </g:trkseg></g:trk>
</g:gpx>
"""

    /** Several tracks with the debris real devices leave: empty and one-point segments, a 0,0 fix, a broken point. */
    val MESSY = """<gpx version="1.1" creator="Some Watch">
  <trk><name>Day 1</name>
    <trkseg></trkseg>
    <trkseg><trkpt lat="-44.70" lon="168.20"/><trkpt lat="-44.71" lon="168.21"/><trkpt lat="0" lon="0"/><trkpt lat="-45.70" lon="168.25"/><trkpt lat="-45.71" lon="168.26"/></trkseg>
    <trkseg><trkpt lat="-44.72" lon="168.22"/></trkseg>
  </trk>
  <trk><trkseg><trkpt lat="-44.71" lon="168.21"/><trkpt lat="-44.72" lon="168.22"/><trkpt lat="north" lon="168.3"/><trkpt lat="-44.73" lon="168.25"/><trkpt lat="-44.74" lon="168.26"/></trkseg></trk>
  <trk><name>Nothing here</name><trkseg/></trk>
</gpx>
"""

    val MALFORMED = """<?xml version="1.0"?>
<gpx version="1.1"><trk><name>Broken</name><trkseg>
<trkpt lat="-41.0" lon="173.0"></trkseg></trk></gpx>
"""

    val TRUNCATED = """<?xml version="1.0"?>
<gpx version="1.1"><trk><name>Cut short</name><trkseg>
<trkpt lat="-41.0" lon="173.0"/><trkpt lat="-41.1" lon="173."""

    val BILLION_LAUGHS = """<?xml version="1.0"?>
<!DOCTYPE lolz [
 <!ENTITY lol "lol">
 <!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">
 <!ENTITY lol3 "&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;&lol2;">
 <!ENTITY lol9 "&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;&lol3;">
]>
<gpx version="1.1"><wpt lat="-41" lon="173"><name>&lol9;</name></wpt></gpx>
"""

    val EXTERNAL_ENTITY = """<?xml version="1.0"?>
<!DOCTYPE gpx [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
<gpx version="1.1"><wpt lat="-41" lon="173"><name>&xxe;</name></wpt></gpx>
"""

    val KML = """<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2"><Document><name>Not GPX</name></Document></kml>
"""

    val HTML = """<!-- saved page --><html><head><title>Download</title></head><body>Sign in</body></html>"""

    /** A track of [n] timed points heading north-east from Wellington, written the way a phone app would. */
    fun longTrack(n: Int, pad: String = ""): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" creator="test"><trk><name>Long</name><trkseg>""")
        for (i in 0 until n) {
            append("<trkpt lat=\"").append(-41.3 + i * 1e-5).append("\" lon=\"").append(174.7 + i * 1e-5).append("\">")
            append("<ele>").append(10 + i % 300).append("</ele><time>2026-02-01T00:00:00Z</time>").append(pad).append("</trkpt>\n")
        }
        append("</trkseg></trk></gpx>")
    }
}
