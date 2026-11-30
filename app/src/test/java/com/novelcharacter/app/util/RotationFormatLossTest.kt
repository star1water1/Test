package com.novelcharacter.app.util

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GIF 회전 사전 고지의 계약 — 무엇을 묻고, 모를 때 어느 쪽으로 기우는가.
 *
 * 회전은 GIF를 다른 형식·다른 이름으로 옮기고 옛 파일을 지운다(되돌릴 수 없다).
 * 그래서 ⓐ GIF만 묻고 ⓑ 여러 장면이면 그 사실까지 적고 ⓒ **구조를 읽지 못하면 보수적으로**
 * "장면을 잃는다" 쪽으로 기운다.
 */
class RotationFormatLossTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)

    /** 논리 화면 서술자 7바이트. [gct]가 참이면 전역 색상표 2칸(6바이트)이 뒤따른다. */
    private fun screen(gct: Boolean) =
        bytes(0x01, 0x00, 0x01, 0x00, if (gct) 0x80 else 0x00, 0x00, 0x00) +
            (if (gct) bytes(0, 0, 0, 0xFF, 0xFF, 0xFF) else ByteArray(0))

    /** 이미지 서술자 한 장 — 지역 색상표 없음, 데이터 서브블록 하나. */
    private fun frame() =
        bytes(0x2C, 0, 0, 0, 0, 0x01, 0x00, 0x01, 0x00, 0x00) + // 서술자
            bytes(0x02) + // LZW 최소 코드 길이
            bytes(0x02, 0x4C, 0x01) + bytes(0x00) // 데이터 서브블록 + 종료

    /** 그래픽 제어 확장(0xF9) — 애니메이션 GIF가 장면마다 두는 블록. */
    private fun graphicControl() =
        bytes(0x21, 0xF9, 0x04, 0x00, 0x0A, 0x00, 0x00) + bytes(0x00)

    /** NETSCAPE 반복 확장 — 서브블록 사슬이 둘인 자리. */
    private fun netscape() =
        bytes(0x21, 0xFF, 0x0B) + ascii("NETSCAPE2.0") + bytes(0x03, 0x01, 0x00, 0x00) + bytes(0x00)

    private fun gif(frames: Int, gct: Boolean = false, trailer: Boolean = true): ByteArray {
        var out = ascii("GIF89a") + screen(gct)
        if (frames > 1) out += netscape()
        repeat(frames) { out += graphicControl() + frame() }
        return if (trailer) out + bytes(0x3B) else out
    }

    private fun temp(name: String, content: ByteArray): File {
        val dir = Files.createTempDirectory("rotation-loss").toFile()
        val file = File(dir, name)
        file.writeBytes(content)
        return file
    }

    @Test fun countsFramesByWalkingBlocks() {
        assertEquals(GifFrameScan.Frames.SINGLE, GifFrameScan.scan(temp("a.gif", gif(1))))
        assertEquals(GifFrameScan.Frames.MULTIPLE, GifFrameScan.scan(temp("b.gif", gif(2))))
        assertEquals(GifFrameScan.Frames.MULTIPLE, GifFrameScan.scan(temp("c.gif", gif(5))))
    }

    @Test fun globalColorTableAndMissingTrailerDoNotConfuseTheCount() {
        // 색상표는 길이가 packed 바이트에 들어 있다 — 건너뛰기를 틀리면 그 뒤가 전부 어긋난다.
        assertEquals(GifFrameScan.Frames.SINGLE, GifFrameScan.scan(temp("d.gif", gif(1, gct = true))))
        assertEquals(GifFrameScan.Frames.MULTIPLE, GifFrameScan.scan(temp("e.gif", gif(3, gct = true))))
        // 꼬리표가 없는 파일도 있다 — 끝까지 걸었으면 센 것을 믿는다.
        assertEquals(GifFrameScan.Frames.SINGLE, GifFrameScan.scan(temp("f.gif", gif(1, trailer = false))))
        assertEquals(GifFrameScan.Frames.MULTIPLE, GifFrameScan.scan(temp("g.gif", gif(2, trailer = false))))
    }

    @Test fun unreadableStructureIsUnknownNotSingle() {
        // GIF가 아니다
        assertEquals(GifFrameScan.Frames.UNKNOWN, GifFrameScan.scan(temp("h.png", bytes(0x89, 0x50, 0x4E, 0x47))))
        // 머리만 있고 장면이 없다
        assertEquals(GifFrameScan.Frames.UNKNOWN, GifFrameScan.scan(temp("i.gif", ascii("GIF89a") + screen(false) + bytes(0x3B))))
        // 서술자 중간에서 끊겼다
        assertEquals(GifFrameScan.Frames.UNKNOWN, GifFrameScan.scan(temp("j.gif", ascii("GIF89a") + screen(false) + bytes(0x2C, 0, 0))))
        // 모르는 블록 — 길이를 몰라 그 뒤를 걸을 수 없다
        assertEquals(GifFrameScan.Frames.UNKNOWN, GifFrameScan.scan(temp("k.gif", ascii("GIF89a") + screen(false) + bytes(0x5A, 0x01))))
        assertEquals(GifFrameScan.Frames.UNKNOWN, GifFrameScan.scan(File("/does/not/exist.gif")))
    }

    @Test fun onlyGifIsAsked() {
        assertNull(RotationFormatLoss.forFile(temp("a.jpg", bytes(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(12))))
        assertNull(RotationFormatLoss.forFile(temp("b.png", bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(8))))
        // WebP·BMP는 잃는 내용이 없고, HEIC·AVIF는 사용자 확정(2026.11.30)으로 현행 유지다.
        assertNull(RotationFormatLoss.forFile(temp("c.webp", ascii("RIFF") + bytes(0, 0, 0, 0) + ascii("WEBPVP8 "))))
        assertNull(RotationFormatLoss.forFile(temp("d.bmp", ascii("BM") + ByteArray(14))))
        assertNull(RotationFormatLoss.forFile(temp("e.heic", bytes(0, 0, 0, 0x18) + ascii("ftyp") + ascii("heic") + ByteArray(4))))
        // 판정은 이름이 아니라 내용으로 한다 — 옛 파일은 내용과 무관하게 `.jpg` 이름이다.
        assertNotNull(RotationFormatLoss.forFile(temp("old_name.jpg", gif(1))))
    }

    @Test fun framesLostOnlyWhenScenesCanBeLost() {
        val single = RotationFormatLoss.forFile(temp("a.gif", gif(1)))
        assertEquals(RotationFormatLoss.Notice(framesLost = false), single)
        val animated = RotationFormatLoss.forFile(temp("b.gif", gif(4)))
        assertEquals(RotationFormatLoss.Notice(framesLost = true), animated)
        // 구조를 읽지 못하는 GIF는 "한 장면"으로 단정하지 않는다 — 모르면 알린다.
        val broken = RotationFormatLoss.forFile(temp("c.gif", ascii("GIF89a") + screen(false) + bytes(0x5A, 0x01)))
        assertTrue(broken!!.framesLost)
    }
}
