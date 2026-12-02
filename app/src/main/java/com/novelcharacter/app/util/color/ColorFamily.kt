package com.novelcharacter.app.util.color

enum class ColorFamily(val label: String, val representative: Int) {
    RED("빨강", 0xD52B30),
    ORANGE("주황", 0xF17B20),
    YELLOW("노랑", 0xF5CF38),
    GREEN("초록", 0x318844),
    TEAL("청록", 0x159A9D),
    BLUE("파랑", 0x356BC1),
    PURPLE("보라", 0x7853AE),
    MAGENTA("자주", 0x9F356F),
    PINK("분홍", 0xE68DAE),
    BROWN("갈색", 0x895539),
    NEUTRAL("무채색", 0x888888);

    companion object {
        fun of(rgb: Int): ColorFamily = of(ColorSpace.toLch(rgb))

        fun of(color: ColorSpace.Lch): ColorFamily {
            val (lightness, chroma, angle) = color
            if (chroma < 0.000001) return NEUTRAL
            val hue = if (angle >= 180) angle - 360 else angle
            return calibratedFamily(lightness, chroma, hue)
        }

        // OKLCH boundaries calibrated with the source workbook. The workbook's family column
        // is used only for verification. Runtime classification reads only the color coordinates.
        private fun calibratedFamily(lightness: Double, chroma: Double, hue: Double): ColorFamily =
            if (hue < 117.3966) {
                if (hue < 38.58364) {
                    if (hue < -64.72769) {
                        if (hue < -135.5247) {
                            if (chroma < 0.01570533) {
                                if (chroma / (1.02 - lightness) < 0.08136849) NEUTRAL else TEAL
                            } else {
                                TEAL
                            }
                        } else {
                            if (chroma < 0.02093156) {
                                if (chroma / (1.02 - lightness) < 0.06572366) NEUTRAL else BLUE
                            } else {
                                if (hue + 150 * chroma < -43.82199) BLUE else PURPLE
                            }
                        }
                    } else {
                        if (hue < 0.6274583) {
                            if (hue < -37.56841) {
                                if (chroma < 0.02821822) NEUTRAL else PURPLE
                            } else {
                                if (chroma < 0.02917846) NEUTRAL else MAGENTA
                            }
                        } else {
                            if (lightness < 0.6963535) {
                                if (chroma < 0.02251588) NEUTRAL else RED
                            } else {
                                if (chroma < 0.01223933) NEUTRAL else PINK
                            }
                        }
                    }
                } else {
                    if (hue < 91.30553) {
                        if (lightness < 0.5727218) {
                            if (chroma / (lightness + 0.02) < 0.039272) {
                                NEUTRAL
                            } else {
                                BROWN
                            }
                        } else {
                            if (chroma / (1.02 - lightness) < 0.05860827) {
                                NEUTRAL
                            } else {
                                if (chroma < 0.01181972) NEUTRAL else ORANGE
                            }
                        }
                    } else {
                        if (chroma / (1.02 - lightness) < 0.09018797) {
                            if (chroma / (lightness + 0.02) < 0.05144143) {
                                NEUTRAL
                            } else {
                                if (hue < 105.2241) BROWN else YELLOW
                            }
                        } else {
                            if (lightness - 2 * chroma < 0.4119609) {
                                if (hue < 105.6198) BROWN else YELLOW
                            } else {
                                if (chroma < 0.01357751) NEUTRAL else YELLOW
                            }
                        }
                    }
                }
            } else {
                if (chroma < 0.02389089) {
                    if (chroma / (1.02 - lightness) < 0.09131038) {
                        if (chroma / (lightness + 0.02) < 0.0524868) {
                            if (chroma / (1.02 - lightness) < 0.08330945) {
                                NEUTRAL
                            } else {
                                NEUTRAL
                            }
                        } else {
                            NEUTRAL
                        }
                    } else {
                        if (chroma < 0.01824634) {
                            if (hue < 156.8904) {
                                NEUTRAL
                            } else {
                                NEUTRAL
                            }
                        } else {
                            GREEN
                        }
                    }
                } else {
                    if (hue < 169.5399) {
                        if (chroma < 0.03424281) {
                            if (chroma / (1.02 - lightness) < 0.10274) {
                                if (lightness - 5 * chroma < 0.3255267) GREEN else NEUTRAL
                            } else {
                                GREEN
                            }
                        } else {
                            if (hue < 119.8076) {
                                if (lightness - 5 * chroma < 0.0210937) YELLOW else GREEN
                            } else {
                                GREEN
                            }
                        }
                    } else {
                        if (lightness - 5 * chroma < 0.08181437) {
                            TEAL
                        } else {
                            if (hue < 178.3397) {
                                if (hue + 70 * lightness < 231.6197) TEAL else GREEN
                            } else {
                                TEAL
                            }
                        }
                    }
                }
            }
    }
}
