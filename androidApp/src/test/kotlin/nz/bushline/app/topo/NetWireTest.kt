package nz.bushline.app.topo

import nz.bushline.shared.geo.LatLon
import nz.bushline.shared.plan.LegMode
import nz.bushline.shared.plan.RunKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NetWireTest {
    /** Little-endian bytes, as the native network writes them. */
    private class Bytes {
        private val out = ByteArrayOutputStream()
        fun u8(v: Int) = apply { out.write(v) }
        fun u16(v: Int) = apply { out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array()) }
        fun u32(v: Int) = apply { out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()) }
        fun u64(v: Long) = apply { out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()) }
        fun f64(v: Double) = apply { out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(v).array()) }
        fun text(s: String) = apply { val b = s.encodeToByteArray(); u16(b.size); out.write(b) }
        fun done(): ByteArray = out.toByteArray()
    }

    @Test fun tilesNeededComeWithTheirByteRanges() {
        val need = NetWire.parse(Bytes().u8(0).u32(2).u32(7).u64(5_000_000_000).u32(1234).u32(8).u64(42).u32(99).done())
        assertEquals(NetWire.Need(listOf(NetWire.Block(7, 5_000_000_000, 1234), NetWire.Block(8, 42, 99))), need)
    }

    @Test fun aWayBecomesALegWithItsRuns() {
        val a = LatLon(-36.8485, 174.7622); val b = LatLon(-36.85, 174.764); val c = LatLon(-36.9, 174.783)
        val bytes = Bytes().u8(1).u8(1).f64(9400.0).u32(2)
            .u8(RunKind.OFF.code).u8(0).f64(24.0).text("").u32(2).f64(a.lat).f64(a.lon).f64(b.lat).f64(b.lon)
            .u8(RunKind.ROAD_SEALED.code).u8(1).f64(9376.0).text("Pūriri Drive").u32(2).f64(b.lat).f64(b.lon).f64(c.lat).f64(c.lon).done()
        val leg = (NetWire.parse(bytes) as NetWire.Way).leg(a, c)
        assertEquals(LegMode.FOLLOWS_LINE, leg.mode)
        assertEquals(listOf(a, b, c), leg.points.map { it.latLon })
        assertEquals(listOf(RunKind.OFF.code to null, RunKind.ROAD_SEALED.code to "Pūriri Drive"), leg.runs.map { it.kind to it.name })
    }

    @Test fun aPlaceIsThereOrNot() {
        assertEquals(NetWire.Place(LatLon(-43.7, 170.1)), NetWire.parse(Bytes().u8(2).u8(1).f64(-43.7).f64(170.1).done()))
        assertEquals(NetWire.Place(null), NetWire.parse(Bytes().u8(2).u8(0).f64(-43.7).f64(170.1).done()))
    }

    @Test fun bytesThatAreNotAnAnswerAreNoAnswer() {
        assertNull(NetWire.parse(null))
        assertNull(NetWire.parse(byteArrayOf()))
        assertNull(NetWire.parse(byteArrayOf(9)))
        // A count far beyond the bytes that follow.
        assertNull(NetWire.parse(Bytes().u8(1).u8(1).f64(1.0).u32(1_000_000).done()))
        assertNull(NetWire.parse(Bytes().u8(0).u32(3).u32(1).done()))
    }

    @Test fun onlyANetworkFileUnderTopoIsAnAddress() {
        val sha = "4622db2636cf73e1ca0d1d766403a32ebd873bcbcfb50f582835c6d596a22da3"
        assertEquals(WalkNetwork.Address("/topo/nz-network-20261124-4622db2636cf.tnk", "nz-network-20261124-4622db2636cf.tnk", 17598226, sha),
            WalkNetwork.address("""{"schemaVersion":1,"url":"/topo/nz-network-20261124-4622db2636cf.tnk","bytes":17598226,"sha256":"$sha"}"""))
        // Without a size and hash the tiles can still be read one at a time; the whole file is never fetched.
        assertEquals(WalkNetwork.Address("/topo/a.tnk", "a.tnk", 0, null), WalkNetwork.address("""{"url":"/topo/a.tnk"}"""))
        assertNull(WalkNetwork.address("""{"url":"https://elsewhere.example/topo/x.tnk"}"""))
        assertNull(WalkNetwork.address("""{"url":"/topo/../v1/x.tnk"}"""))
        assertNull(WalkNetwork.address("""{"url":"/topo/pack.tpk"}"""))
    }
}
