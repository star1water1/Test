package com.novelcharacter.app.util

import java.io.File
import java.io.InputStream

/**
 * GIF가 **몇 장면인가** — 블록을 걸어 이미지 서술자(0x2C)를 센다. 순수 로직(JVM 시험이 잠근다).
 *
 * 회전 고지가 이것을 쓴다. 안드로이드는 GIF로 다시 쓸 수 없어 회전이 그 장을 다른 형식으로
 * 옮기는데([ImageRotation]), `BitmapFactory`는 첫 장면만 읽는다 — 여러 장면이 담긴 GIF는
 * **나머지 장면이 그 순간 사라진다.** 한 장면짜리 GIF는 잃을 장면이 없으므로, 고지 문구가
 * 둘로 갈린다. 매직 바이트만으로는 가를 수 없어 블록을 걸어야 한다.
 *
 * **모르면 [Frames.UNKNOWN]이다.** 구조가 규격을 벗어나면 "한 장면"이라고 단정하지 않는다 —
 * 고지 쪽이 그것을 "여러 장면일 수 있다"로 받아 보수적으로 알린다(변수 제어: 모르면 알린다).
 *
 * 전수를 세지 않고 **둘째를 보는 순간 멈춘다.** 필요한 판정이 "하나인가 둘 이상인가"뿐이라서다.
 */
object GifFrameScan {

    enum class Frames {
        /** 이미지 서술자가 하나다 — 회전이 잃을 장면이 없다. */
        SINGLE,
        /** 둘 이상이다 — 회전은 첫 장면만 남긴다. */
        MULTIPLE,
        /** GIF가 아니거나 구조를 신뢰할 수 없다. */
        UNKNOWN
    }

    private const val EXTENSION_INTRODUCER = 0x21
    private const val IMAGE_DESCRIPTOR = 0x2C
    private const val TRAILER = 0x3B

    /** 파일을 열어 센다. 읽지 못하면 [Frames.UNKNOWN] — 던지지 않는다. */
    fun scan(file: File): Frames = runCatching {
        file.inputStream().buffered().use { scan(it) }
    }.getOrDefault(Frames.UNKNOWN)

    /** [input]을 머리부터 걸어 센다. 스트림은 호출자가 닫는다. */
    fun scan(input: InputStream): Frames {
        val header = ByteArray(6)
        if (!readFully(input, header)) return Frames.UNKNOWN
        val signature = String(header, Charsets.US_ASCII)
        if (signature != "GIF87a" && signature != "GIF89a") return Frames.UNKNOWN

        // 논리 화면 서술자 7바이트 — 그중 packed 바이트가 전역 색상표의 유무와 크기를 든다.
        val screen = ByteArray(7)
        if (!readFully(input, screen)) return Frames.UNKNOWN
        if (!skipColorTable(input, screen[4].toInt() and 0xFF)) return Frames.UNKNOWN

        var frames = 0
        while (true) {
            when (input.read()) {
                // 끝까지 걸었다 — 꼬리표가 없는 파일도 있어 EOF와 꼬리표를 같게 본다.
                -1, TRAILER -> return settle(frames)
                EXTENSION_INTRODUCER -> {
                    if (input.read() < 0) return Frames.UNKNOWN // 확장 라벨
                    if (!skipSubBlocks(input)) return Frames.UNKNOWN
                }
                IMAGE_DESCRIPTOR -> {
                    frames++
                    if (frames >= 2) return Frames.MULTIPLE // 둘을 봤으면 더 셀 이유가 없다
                    val descriptor = ByteArray(9)
                    if (!readFully(input, descriptor)) return Frames.UNKNOWN
                    if (!skipColorTable(input, descriptor[8].toInt() and 0xFF)) return Frames.UNKNOWN
                    if (input.read() < 0) return Frames.UNKNOWN // LZW 최소 코드 길이
                    if (!skipSubBlocks(input)) return Frames.UNKNOWN
                }
                // 블록 사이의 0 패딩을 두는 파일이 있다 — 규격 이탈로 보지 않고 넘긴다.
                0x00 -> Unit
                // 모르는 블록은 길이를 알 수 없어 그 뒤를 걸을 수 없다.
                else -> return Frames.UNKNOWN
            }
        }
    }

    /** 이미지가 하나도 없는 GIF는 센 결과를 신뢰하지 않는다. */
    private fun settle(frames: Int): Frames = when {
        frames >= 2 -> Frames.MULTIPLE
        frames == 1 -> Frames.SINGLE
        else -> Frames.UNKNOWN
    }

    /** packed 바이트의 최상위 비트가 서면 색상표가 뒤따른다 — 그 크기만큼 건너뛴다. */
    private fun skipColorTable(input: InputStream, packed: Int): Boolean {
        if (packed and 0x80 == 0) return true
        val entries = 1 shl ((packed and 0x07) + 1)
        return skipFully(input, 3L * entries)
    }

    /** 길이 바이트로 이어지는 서브블록 사슬을 0 길이까지 건너뛴다. */
    private fun skipSubBlocks(input: InputStream): Boolean {
        while (true) {
            val length = input.read()
            if (length < 0) return false
            if (length == 0) return true
            if (!skipFully(input, length.toLong())) return false
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    /** `skip`은 요청보다 적게 건너뛸 수 있다 — 다 건너뛸 때까지 민다. */
    private fun skipFully(input: InputStream, count: Long): Boolean {
        var left = count
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) {
                if (input.read() < 0) return false
                left--
            } else {
                left -= skipped
            }
        }
        return true
    }
}
