package com.novelcharacter.app.util.color

/** The allowlist is the distribution boundary. Unrecognized workbook categories are import-only. */
object BundledColorPacks {
    // AGP inflates assets ending in .gz and strips that extension during packaging.
    const val ASSET = "color_packs/bundled.tsv.gzip"

    private val categories = mapOf(
        "XKCD" to "xkcd",
        "CSS" to "css",
        "X11" to "x11",
        "ISCC–NBS" to "iscc_nbs",
        "ISCC–NBS 역사 색명" to "iscc_nbs_historical",
        "리지웨이 역사 색표" to "ridgway",
        "와다 산조 역사 색표" to "wada_sanzo",
        "역사 색표" to "historical_charts",
        "암석 색표" to "rock",
        "한국 전통색" to "korean_traditional",
        "일본 전통색" to "japanese_traditional",
        "중국 전통·명명색" to "chinese_traditional",
        "한국 KS 계통색" to "korean_ks",
        "일본 JIS 관용색" to "japanese_jis",
        "한국어 색명 조사" to "korean_survey",
        "중국어 색명 조사" to "chinese_survey",
        "스페인어 색명 조사" to "spanish_survey",
        "독일어 색명 조사" to "german_survey",
        "프랑스어 색명 조사" to "french_survey",
        "페르시아어 색명 조사" to "persian_survey",
        "러시아어 색명 조사" to "russian_survey",
        "포르투갈어 색명 조사" to "portuguese_survey",
        "네덜란드어 색명 조사" to "dutch_survey",
        "스웨덴어 색명 조사" to "swedish_survey",
        "폴란드어 색명 조사" to "polish_survey",
        "핀란드어 색명 조사" to "finnish_survey",
        "루마니아어 색명 조사" to "romanian_survey",
        "스페인어 색명표" to "spanish_names",
        "독일어 색명표" to "german_names",
        "프랑스어 색명표" to "french_names",
        "서울 대표색" to "seoul",
        "보석·광물" to "gem_mineral",
        "역사적 안료" to "pigment",
        "의복·염료" to "clothing_dye",
        "일반·역사 색명" to "general_historical",
        "문학·창작 참고 명칭" to "literary_names",
        "한국어 자연색" to "korean_natural",
        "참고색" to "reference",
        "Name That Color" to "name_that_color",
        "탱고·확장 UI 색상" to "tango"
    )

    fun idFor(category: String): String? = categories[category]

    fun withAttribution(pack: ColorPack): ColorPack {
        val credit = when (pack.id) {
            "xkcd" -> "xkcd Color Survey · Randall Munroe · CC0"
            "name_that_color" -> "Name That Color · Chirag Mehta · Creative Commons Attribution 2.5"
            "tango" -> "Tango Desktop Project"
            else -> return pack
        }
        return pack.copy(attribution = credit + "\n" + pack.attribution)
    }
}
