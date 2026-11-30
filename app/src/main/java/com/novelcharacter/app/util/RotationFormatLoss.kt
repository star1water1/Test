package com.novelcharacter.app.util

import java.io.File

/**
 * 회전이 **형식을 바꿔야 하는 장**인가, 그때 무엇을 잃는가 — 사전 고지의 판정. 순수 로직(JVM 시험이 잠근다).
 *
 * 회전은 대개 되돌릴 수 있다 — 세 번 더 누르면 제자리이고, JPEG는 EXIF 태그만 고쳐 픽셀을 건드리지
 * 않는다. 그래서 확인창이 없었다(R-4가 요구하는 것은 *되돌릴 수 없는* 처분의 사전 고지다).
 *
 * **GIF는 그 예외다.** 안드로이드는 GIF로 다시 쓸 수 없어 회전본이 다른 형식·다른 이름이 되고
 * ([ImageRotation]), 참조가 옮겨간 뒤 **옛 파일은 지워진다.** 여러 장면이 담긴 GIF라면 `BitmapFactory`가
 * 첫 장면만 읽으므로 나머지 장면은 그 순간 사라진다. 세 번 더 돌려도 GIF로 돌아오지 않는다 —
 * 되돌릴 수 없는 처분이므로 실행 전에 알리고 취소 경로를 남긴다(R-4).
 *
 * **BMP·HEIC·AVIF는 여기 넣지 않는다.** BMP는 장면이 하나뿐이라 잃는 내용이 없고(이름만 바뀐다),
 * HEIC·AVIF는 시퀀스를 담을 수 있으나 **사용자 확정(2026.11.30)으로 현행 유지**다 —
 * 확정 20장에 적혀 있으니 같은 것을 다시 묻거나 임의로 넓히지 않는다.
 */
object RotationFormatLoss {

    /**
     * 사전 고지가 필요한 장의 내용.
     *
     * @property framesLost 첫 장면만 남는가 — 여러 장면이거나, 구조를 읽지 못해 **모를 때**도 참이다
     *   (모르는 것을 "한 장면"으로 단정해 조용히 넘기지 않는다).
     */
    data class Notice(val framesLost: Boolean)

    /**
     * [file]을 돌리기 전에 알려야 할 것. 알릴 것이 없으면 null.
     *
     * 판정은 **이름이 아니라 내용**으로 한다 — 옛 파일은 내용과 무관하게 `.jpg` 이름이라
     * 확장자를 믿을 수 없다([ImageFileFormat]).
     */
    fun forFile(file: File): Notice? {
        if (ImageFileFormat.sniff(file) != ImageFileFormat.Kind.GIF) return null
        return Notice(framesLost = GifFrameScan.scan(file) != GifFrameScan.Frames.SINGLE)
    }
}
