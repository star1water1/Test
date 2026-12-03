#!/bin/bash
# 커스텀 뷰 프로브 — Android 프레임워크 스텁으로 그리기 계층을 **진짜 타입 검사**한다.
#
# **왜 있는가:** 이 환경에는 `android.jar`가 없어서 `differential_compile.sh`는 `View`를
# 상속한 파일 하나당 수십 건의 "unresolved reference"를 낸다(상위 타입이 미해석이면 그
# 파일 전체가 무너진다). 그래서 진짜 오타·시그니처 오류가 그 노이즈에 묻히고,
# `probe_compile.sh`는 아예 `ui/**`를 범위 밖으로 뒀다 — **그 계층의 증명이 CI뿐이었다.**
#
# 이 스크립트는 **그리기·터치 API만 골라 스텁**을 세워(Canvas·Paint·Path·View…) 대상
# 커스텀 뷰를 컴파일한다. 잡히는 것은 메서드 이름·인자 타입·널 안전성처럼 기계가 볼 수
# 있는 자리다. **잡히지 않는 것은 "보이는 것"이다** — 렌더 결과·색 대비·터치 실물감은
# 여전히 CI 초록과 실기기 확인의 몫이다(CLAUDE.md 세션 착수 규칙 4번).
#
# **스텁은 실제 Android API 시그니처와 같아야 한다.** 다르게 적으면 이 프로브는 거짓
# 안심을 준다 — 아래 스텁을 고칠 때는 반드시 실제 API 문서를 대조할 것.
#
# 사용법: JARS_DIR=/path/to/jars tools/probe_view_compile.sh /tmp/view-probe.txt
set -eu

SP="${JARS_DIR:?JARS_DIR를 지정하세요 (setup_jvm_env.sh가 만든 곳)}"
OUT="${1:?출력 파일 경로가 필수 인자입니다}"
REPO="${REPO:-$(cd "$(dirname "$0")/.." && pwd)}"
. "$(cd "$(dirname "$0")" && pwd)/jvm_env_versions.sh"   # jar 버전 단일 소스 (B-84)
WORK="$SP/view-probe-work"
rm -rf "$WORK"
mkdir -p "$WORK"

# ── 1. 프레임워크 스텁 (그리기·터치에 실제로 쓰는 멤버만) ──
# 세우는 것: Context·Resources(+Configuration)·DisplayMetrics·Log·Handler·SuppressLint ·
#   Canvas·Paint·Path·PointF·Color·PathEffect류 · View·MotionEvent·제스처 인식기 둘 ·
#   FrameLayout·ScrollView·NestedScrollView·Toast · ContextCompat · R.
# **여기 없는 멤버를 지어 넣지 말 것** — 반환 타입을 얼버무린 스텁은 오류를 못 잡으면서
# 잡은 척을 한다. 쓰는 것만 세우고, 쓰는 것은 실제 시그니처 그대로 적는다.
# 패키지마다 파일을 나눈다 — 한 파일에 `package`를 여럿 적으면 컴파일이 **시작조차 못 하고**
# 오류 0으로 보인다(이 스크립트를 쓰면서 실제로 겪었다. 아래 0건 판정이 그래서 있다).
cat > "$WORK/ContextStub.kt" <<'EOF'
// 프로브 전용. 실제 소스가 아니며 Gradle 소스셋 밖에 있다.
package android.content
open class Context {
    fun getColor(id: Int): Int = 0
    fun getString(id: Int): String = ""
    fun getString(id: Int, vararg args: Any?): String = ""
    val resources: android.content.res.Resources get() = android.content.res.Resources()
    val theme: android.content.res.Resources.Theme get() = android.content.res.Resources.Theme()
}
EOF
cat > "$WORK/ResourcesStub.kt" <<'EOF'
package android.content.res
class Resources {
    class Theme {
        fun resolveAttribute(resId: Int, outValue: android.util.TypedValue, resolveRefs: Boolean): Boolean = false
    }
    val displayMetrics: android.util.DisplayMetrics get() = android.util.DisplayMetrics()
    val configuration: Configuration get() = Configuration()
}
// 다크 모드 판정용 — 값도 실제와 같게 둔다(마스크 연산이라 값이 틀리면 조건이 뒤집힌다).
class Configuration {
    @JvmField var uiMode: Int = 0
    companion object {
        const val UI_MODE_NIGHT_MASK: Int = 0x30
        const val UI_MODE_NIGHT_NO: Int = 0x10
        const val UI_MODE_NIGHT_YES: Int = 0x20
    }
}
EOF
cat > "$WORK/AnnotationStub.kt" <<'EOF'
package android.annotation
// 실제 @SuppressLint의 @Target은 TYPE·FIELD·METHOD·PARAMETER·CONSTRUCTOR·LOCAL_VARIABLE이다.
@Target(
    AnnotationTarget.CLASS, AnnotationTarget.FIELD, AnnotationTarget.FUNCTION,
    AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.LOCAL_VARIABLE, AnnotationTarget.PROPERTY_GETTER,
    AnnotationTarget.PROPERTY_SETTER
)
@Retention(AnnotationRetention.BINARY)
annotation class SuppressLint(vararg val value: String)
EOF
cat > "$WORK/OsStub.kt" <<'EOF'
package android.os
object SystemClock { fun elapsedRealtime(): Long = 0L }
// 길게 누르기 타이머용 — View.getHandler()가 돌려주는 것이다.
class Handler {
    fun removeCallbacks(r: Runnable) {}
    fun postDelayed(r: Runnable, delayMillis: Long): Boolean = true
}
EOF
cat > "$WORK/UtilStub.kt" <<'EOF'
package android.util
class DisplayMetrics {
    @JvmField var density: Float = 1f
    @JvmField var scaledDensity: Float = 1f
    @JvmField var heightPixels: Int = 0
}
interface AttributeSet
class TypedValue {
    @JvmField var resourceId: Int = 0
    @JvmField var data: Int = 0
    companion object {
        const val COMPLEX_UNIT_SP: Int = 2
        fun applyDimension(unit: Int, value: Float, metrics: DisplayMetrics): Float = value
    }
}
// 실제 API는 int를 돌려주는 static 메서드다.
object Log {
    fun w(tag: String, msg: String): Int = 0
    fun w(tag: String, msg: String, tr: Throwable): Int = 0
}
EOF
cat > "$WORK/GraphicsStub.kt" <<'EOF'
package android.graphics
class Color {
    companion object {
        const val BLACK: Int = 0; const val WHITE: Int = 0; const val TRANSPARENT: Int = 0
        const val RED: Int = 0xFFFF0000.toInt()
        const val YELLOW: Int = 0xFFFFFF00.toInt()
        const val GREEN: Int = 0xFF00FF00.toInt()
        const val CYAN: Int = 0xFF00FFFF.toInt()
        const val BLUE: Int = 0xFF0000FF.toInt()
        const val MAGENTA: Int = 0xFFFF00FF.toInt()
        fun rgb(red: Int, green: Int, blue: Int): Int = 0
        fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int = 0
        fun red(color: Int): Int = 0
        fun green(color: Int): Int = 0
        fun blue(color: Int): Int = 0
        fun alpha(color: Int): Int = 0
        fun colorToHSV(color: Int, hsv: FloatArray) {}
        // 실제 API는 형식이 어긋나면 IllegalArgumentException을 던진다 — 부르는 쪽이
        // try/catch로 감싸는 것이 그래서다(코틀린은 검사 예외가 없어 시그니처에 안 적힌다).
        fun parseColor(colorString: String): Int = 0
    }
}
open class Paint(flags: Int) {
    constructor() : this(0)
    companion object {
        const val ANTI_ALIAS_FLAG: Int = 1
        const val FILTER_BITMAP_FLAG: Int = 2
    }
    enum class Style { FILL, STROKE, FILL_AND_STROKE }
    enum class Join { MITER, ROUND, BEVEL }
    enum class Cap { BUTT, ROUND, SQUARE }
    enum class Align { LEFT, CENTER, RIGHT }
    var color: Int = 0
    var alpha: Int = 255
    var style: Style = Style.FILL
    var strokeWidth: Float = 0f
    var strokeJoin: Join = Join.MITER
    var strokeCap: Cap = Cap.BUTT
    var textSize: Float = 12f
    var textAlign: Align = Align.LEFT
    var isFakeBoldText: Boolean = false
    var pathEffect: PathEffect? = null
    var shader: Shader? = null
    var isFilterBitmap: Boolean = false
    class FontMetrics {
        @JvmField var ascent: Float = 0f
        @JvmField var descent: Float = 0f
    }
    val fontMetrics: FontMetrics get() = FontMetrics()
    fun measureText(text: String): Float = 0f
    fun descent(): Float = 0f
    fun ascent(): Float = 0f
    val fontSpacing: Float get() = textSize
}
open class PathEffect
class DashPathEffect(intervals: FloatArray, phase: Float) : PathEffect()
class CornerPathEffect(radius: Float) : PathEffect()
class Path {
    enum class Direction { CW, CCW }
    fun addOval(oval: RectF, dir: Direction) {}
    fun addCircle(x: Float, y: Float, radius: Float, dir: Direction) {}
    fun reset() {}
    fun rewind() {}
    fun moveTo(x: Float, y: Float) {}
    fun lineTo(x: Float, y: Float) {}
    fun quadTo(x1: Float, y1: Float, x2: Float, y2: Float) {}
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {}
    fun close() {}
}
// 실제 API는 x·y가 public 필드다(프로퍼티가 아니라). 보조 생성자가 실제로 값을 넣는 것은
// 이 프로브가 컴파일만 보더라도 스텁이 거짓을 말하지 않게 하기 위함이다.
class PointF() {
    constructor(x: Float, y: Float) : this() { this.x = x; this.y = y }
    @JvmField var x: Float = 0f
    @JvmField var y: Float = 0f
}
class RectF() {
    constructor(left: Float, top: Float, right: Float, bottom: Float) : this()
    var left: Float = 0f
    var top: Float = 0f
    var right: Float = 0f
    var bottom: Float = 0f
    fun set(left: Float, top: Float, right: Float, bottom: Float) {}
    fun centerX(): Float = 0f
    fun centerY(): Float = 0f
    val isEmpty: Boolean get() = true
    fun width(): Float = 0f
    fun height(): Float = 0f
    fun contains(x: Float, y: Float): Boolean = false
}
class Rect(@JvmField var left: Int, @JvmField var top: Int, @JvmField var right: Int, @JvmField var bottom: Int)
open class Shader { enum class TileMode { CLAMP, REPEAT, MIRROR, DECAL } }
class SweepGradient(cx: Float, cy: Float, colors: IntArray, positions: FloatArray?) : Shader()
class RadialGradient(cx: Float, cy: Float, radius: Float, color0: Int, color1: Int, tileMode: Shader.TileMode) : Shader()
class Typeface { companion object { const val BOLD: Int = 1 } }
class ColorSpace {
    enum class Named { SRGB }
    companion object { fun get(name: Named): ColorSpace = ColorSpace() }
}
class Bitmap {
    enum class Config { ARGB_8888 }
    val width: Int get() = 0
    val height: Int get() = 0
    fun recycle() {}
    fun getPixel(x: Int, y: Int): Int = 0
    companion object {
        fun createBitmap(source: Bitmap, x: Int, y: Int, width: Int, height: Int, matrix: Matrix?, filter: Boolean): Bitmap = Bitmap()
    }
}
class BitmapFactory {
    class Options {
        @JvmField var inPreferredConfig: Bitmap.Config? = null
        @JvmField var inPreferredColorSpace: ColorSpace? = null
        @JvmField var inJustDecodeBounds: Boolean = false
        @JvmField var outWidth: Int = 0
        @JvmField var outHeight: Int = 0
    }
    companion object { fun decodeFile(pathName: String, opts: Options?): Bitmap? = null }
}
class BitmapRegionDecoder {
    val width: Int get() = 0
    val height: Int get() = 0
    fun decodeRegion(rect: Rect, options: BitmapFactory.Options?): Bitmap? = null
    fun recycle() {}
    companion object { fun newInstance(pathName: String, isShareable: Boolean): BitmapRegionDecoder? = null }
}
class Canvas {
    fun save(): Int = 0
    fun restore() {}
    fun translate(dx: Float, dy: Float) {}
    fun scale(sx: Float, sy: Float) {}
    fun clipPath(path: Path): Boolean = true
    fun clipRect(rect: RectF): Boolean = true
    fun drawPath(path: Path, paint: Paint) {}
    fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: Paint) {}
    fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {}
    fun drawLine(startX: Float, startY: Float, stopX: Float, stopY: Float, paint: Paint) {}
    fun drawOval(oval: RectF, paint: Paint) {}
    fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) {}
    // 좌표 7개짜리 오버로드는 API 21에 들어왔다(앱의 minSdk는 26이라 쓸 수 있다).
    fun drawRoundRect(left: Float, top: Float, right: Float, bottom: Float, rx: Float, ry: Float, paint: Paint) {}
    fun drawText(text: String, x: Float, y: Float, paint: Paint) {}
    fun drawBitmap(bitmap: Bitmap, src: Rect?, dst: RectF, paint: Paint?) {}
}
// 확대·이동을 다루는 뷰가 쓰는 행렬 (B-166 — `ui/character/ZoomableImageView.kt`).
// 실제 API는 `post*`가 **Boolean을 돌려준다**(성공 여부). void로 적으면 반환값을 쓰는
// 코드를 이 프로브가 통과시켜 버린다.
class Matrix {
    fun reset() {}
    fun postScale(sx: Float, sy: Float, px: Float, py: Float): Boolean = true
    fun postTranslate(dx: Float, dy: Float): Boolean = true
    fun postScale(sx: Float, sy: Float): Boolean = true
    fun postRotate(degrees: Float): Boolean = true
}
EOF
cat > "$WORK/ViewStub.kt" <<'EOF'
package android.view
object HapticFeedbackConstants { const val CLOCK_TICK: Int = 4 }
class ViewConfiguration {
    val scaledTouchSlop: Int get() = 0
    companion object { fun get(context: android.content.Context): ViewConfiguration = ViewConfiguration() }
}
class MotionEvent {
    companion object {
        const val ACTION_DOWN: Int = 0
        const val ACTION_UP: Int = 1
        const val ACTION_MOVE: Int = 2
        const val ACTION_CANCEL: Int = 3
    }
    // `action`과 `actionMasked`는 실제로도 **다른** 게터다(전자는 포인터 인덱스를 포함한다).
    // 하나로 합치면 이 프로브가 둘의 혼동을 못 잡는다.
    val action: Int get() = 0
    val actionMasked: Int get() = 0
    val x: Float get() = 0f
    val y: Float get() = 0f
}
interface ViewParent { fun requestDisallowInterceptTouchEvent(disallow: Boolean) }
// 제스처 인식기 둘 — 실제 API는 리스너 인터페이스와 그 기본 구현(Simple…)을 중첩으로 둔다.
// **`onScroll`의 첫 인자가 nullable인 것은 API 33에서 바뀐 시그니처다**(앱의 compileSdk는 35).
// 여기서 non-null로 적으면 `MotionEvent?`로 재정의한 실제 코드가 "재정의 대상 없음"으로 죽는다.
open class GestureDetector(context: android.content.Context, listener: OnGestureListener) {
    interface OnGestureListener {
        fun onDown(e: MotionEvent): Boolean
        fun onShowPress(e: MotionEvent)
        fun onSingleTapUp(e: MotionEvent): Boolean
        fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean
        fun onLongPress(e: MotionEvent)
        fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean
    }
    // 실제 API는 두 번 누르기를 **별도 인터페이스**로 두고 `SimpleOnGestureListener`가 둘 다
    // 구현한다 — 합쳐 적으면 `OnGestureListener`만 구현한 코드가 여기서 죽는다.
    interface OnDoubleTapListener {
        fun onSingleTapConfirmed(e: MotionEvent): Boolean
        fun onDoubleTap(e: MotionEvent): Boolean
        fun onDoubleTapEvent(e: MotionEvent): Boolean
    }
    open class SimpleOnGestureListener : OnGestureListener, OnDoubleTapListener {
        override fun onDown(e: MotionEvent): Boolean = false
        override fun onShowPress(e: MotionEvent) {}
        override fun onSingleTapUp(e: MotionEvent): Boolean = false
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean = false
        override fun onLongPress(e: MotionEvent) {}
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean = false
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean = false
        override fun onDoubleTap(e: MotionEvent): Boolean = false
        override fun onDoubleTapEvent(e: MotionEvent): Boolean = false
    }
    fun onTouchEvent(ev: MotionEvent): Boolean = false
}
open class ScaleGestureDetector(context: android.content.Context, listener: OnScaleGestureListener) {
    interface OnScaleGestureListener {
        fun onScale(detector: ScaleGestureDetector): Boolean
        fun onScaleBegin(detector: ScaleGestureDetector): Boolean
        fun onScaleEnd(detector: ScaleGestureDetector)
    }
    open class SimpleOnScaleGestureListener : OnScaleGestureListener {
        override fun onScale(detector: ScaleGestureDetector): Boolean = false
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean = true
        override fun onScaleEnd(detector: ScaleGestureDetector) {}
    }
    fun onTouchEvent(event: MotionEvent): Boolean = false
    val scaleFactor: Float get() = 1f
    // 확대의 중심점 — 이것이 없으면 확대가 늘 화면 좌상단을 기준으로 돈다 (B-166).
    val focusX: Float get() = 0f
    val focusY: Float get() = 0f
}
open class View(context: android.content.Context, attrs: android.util.AttributeSet?, defStyleAttr: Int) {
    constructor(context: android.content.Context) : this(context, null, 0)
    val context: android.content.Context = context
    val resources: android.content.res.Resources get() = context.resources
    val parent: ViewParent? get() = null
    val width: Int get() = 0
    val height: Int get() = 0
    val paddingLeft: Int get() = 0
    val paddingTop: Int get() = 0
    val paddingRight: Int get() = 0
    val paddingBottom: Int get() = 0
    var contentDescription: CharSequence? = null
    var isFocusable: Boolean = false
    fun performHapticFeedback(feedbackConstant: Int): Boolean = false
    fun setBackgroundColor(color: Int) {}
    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {}
    // 실제 API는 붙어 있지 않으면 null을 준다 — 그래서 부르는 쪽이 `handler?.`로 쓴다.
    val handler: android.os.Handler? get() = null
    fun invalidate() {}
    protected open fun onDraw(canvas: android.graphics.Canvas) {}
    protected open fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {}
    open fun onTouchEvent(event: android.view.MotionEvent): Boolean = false
    open fun performClick(): Boolean = false
    open fun performLongClick(): Boolean = false
    protected open fun onAttachedToWindow() {}
    protected open fun onDetachedFromWindow() {}
    protected open fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {}
    protected fun setMeasuredDimension(measuredWidth: Int, measuredHeight: Int) {}
    // 실제 API는 View의 public static 메서드다 — 하위 클래스에서 이름만으로 부른다.
    fun resolveSize(size: Int, measureSpec: Int): Int = size
    // 실제 API는 View의 public static 중첩 클래스다 — 값도 실제와 같게 둔다
    // (모드는 상위 2비트: UNSPECIFIED=0, EXACTLY=1<<30, AT_MOST=2<<30).
    object MeasureSpec {
        const val UNSPECIFIED: Int = 0
        const val EXACTLY: Int = 1073741824
        const val AT_MOST: Int = -2147483648
        fun getMode(measureSpec: Int): Int = 0
        fun getSize(measureSpec: Int): Int = 0
        fun makeMeasureSpec(size: Int, mode: Int): Int = 0
    }
}
open class ViewGroup(context: android.content.Context, attrs: android.util.AttributeSet?, defStyleAttr: Int)
    : View(context, attrs, defStyleAttr) {
    constructor(context: android.content.Context) : this(context, null, 0)
}
EOF
# 상한 스크롤(B-98)의 상위 타입 — `ui/common/CappedScrollView.kt`가 이 둘을 상속한다.
cat > "$WORK/ScrollStub.kt" <<'EOF'
package android.widget
open class FrameLayout(context: android.content.Context, attrs: android.util.AttributeSet?, defStyleAttr: Int)
    : android.view.ViewGroup(context, attrs, defStyleAttr) {
    constructor(context: android.content.Context) : this(context, null, 0)
}
open class ScrollView(context: android.content.Context, attrs: android.util.AttributeSet?, defStyleAttr: Int)
    : FrameLayout(context, attrs, defStyleAttr) {
    constructor(context: android.content.Context) : this(context, null, 0)
}
EOF
cat > "$WORK/NestedScrollStub.kt" <<'EOF'
package androidx.core.widget
open class NestedScrollView(context: android.content.Context, attrs: android.util.AttributeSet?, defStyleAttr: Int)
    : android.widget.FrameLayout(context, attrs, defStyleAttr) {
    constructor(context: android.content.Context) : this(context, null, 0)
}
EOF
# ScrollStub과 같은 `android.widget` 패키지지만 파일을 나눈다 — 한 파일에 `package`를
# 여럿 적는 것이 금지일 뿐, 한 패키지를 여러 파일이 나눠 갖는 것은 문제가 없다.
cat > "$WORK/ToastStub.kt" <<'EOF'
package android.widget
class Toast {
    companion object {
        const val LENGTH_SHORT: Int = 0
        const val LENGTH_LONG: Int = 1
        fun makeText(context: android.content.Context, text: CharSequence, duration: Int): Toast = Toast()
        fun makeText(context: android.content.Context, resId: Int, duration: Int): Toast = Toast()
    }
    fun show() {}
}
EOF
# 확대 뷰(B-166)의 상위 타입 둘 — `ui/character/ZoomableImageView.kt`가 `AppCompatImageView`를
# 상속하고, 그것이 다시 `ImageView`를 상속한다.
#
# **`scaleType`은 프로퍼티로, `setImageMatrix`는 함수로 적는다 — 그것이 실제 모양이다.**
# 자바의 getter/setter 쌍(`getScaleType`/`setScaleType`)은 코틀린에서 합성 프로퍼티로 보이고,
# `setImageMatrix`는 짝이 되는 게터를 부르는 쪽이 안 쓰므로 함수 그대로 남는다. 둘을 뒤집어
# 적으면 **실제로는 컴파일되는 코드가 여기서 죽거나 그 반대**가 되어 프로브가 거짓을 말한다.
#
# `getImageMatrix`는 **일부러 안 세운다.** 쓰는 것만 세운다는 이 파일의 규칙이기도 하고,
# 하필 `ZoomableImageView`가 같은 이름의 private 필드를 들고 있어 있으나 마나다.
cat > "$WORK/ImageViewStub.kt" <<'EOF'
package android.widget
open class ImageView(context: android.content.Context, attrs: android.util.AttributeSet?, defStyleAttr: Int)
    : android.view.View(context, attrs, defStyleAttr) {
    constructor(context: android.content.Context) : this(context, null, 0)
    enum class ScaleType { MATRIX, FIT_XY, FIT_START, FIT_CENTER, FIT_END, CENTER, CENTER_CROP, CENTER_INSIDE }
    var scaleType: ScaleType = ScaleType.FIT_CENTER
    fun setImageMatrix(matrix: android.graphics.Matrix) {}
}
EOF
cat > "$WORK/AppCompatImageViewStub.kt" <<'EOF'
package androidx.appcompat.widget
open class AppCompatImageView(context: android.content.Context, attrs: android.util.AttributeSet?, defStyleAttr: Int)
    : android.widget.ImageView(context, attrs, defStyleAttr) {
    constructor(context: android.content.Context) : this(context, null, 0)
}
EOF
# 커스텀 뷰가 색을 읽는 경로다. `Context.getColor`와 갈라 두는 것은 실제로도 다른 API이기
# 때문이고, 여기 없는 멤버(getDrawable 등)를 지어 넣지 않는 것은 반환 타입을 `Any?` 따위로
# 적으면 **스텁이 거짓을 말하기** 때문이다 — 쓰는 것만 세운다.
cat > "$WORK/ContextCompatStub.kt" <<'EOF'
package androidx.core.content
object ContextCompat {
    fun getColor(context: android.content.Context, id: Int): Int = 0
}
EOF
cat > "$WORK/TextStub.kt" <<'EOF'
package android.text
class TextPaint(paint: android.graphics.Paint) : android.graphics.Paint()
object TextUtils {
    enum class TruncateAt { START, MIDDLE, END, MARQUEE }
    fun ellipsize(text: CharSequence, paint: TextPaint, available: Float, where: TruncateAt): CharSequence = text
}
EOF
cat > "$WORK/ExifStub.kt" <<'EOF'
package android.media
class ExifInterface {
    constructor(filename: String)
    constructor(inputStream: java.io.InputStream)
    fun getAttributeInt(tag: String, defaultValue: Int): Int = defaultValue
    fun setAttribute(tag: String, value: String?) {}
    fun saveAttributes() {}
    companion object { const val TAG_ORIENTATION: String = "Orientation" }
}
EOF
cat > "$WORK/ColorAnalysisWidgetsStub.kt" <<'EOF'
package android.widget
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup

open class LinearLayout(context: Context) : ViewGroup(context) {
    var orientation: Int = HORIZONTAL
    var weightSum: Float = 0f
    fun addView(child: View) {}
    fun addView(child: View, params: LayoutParams) {}
    fun removeAllViews() {}
    class LayoutParams(val width: Int, val height: Int, val weight: Float) {
        constructor(width: Int, height: Int) : this(width, height, 0f)
        var bottomMargin: Int = 0
        companion object { const val MATCH_PARENT: Int = -1 }
    }
    companion object { const val HORIZONTAL: Int = 0; const val VERTICAL: Int = 1 }
}
interface Adapter
interface SpinnerAdapter : Adapter
open class AdapterView<T : Adapter>(context: Context) : ViewGroup(context) {
    interface OnItemSelectedListener {
        fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long)
        fun onNothingSelected(parent: AdapterView<*>?)
    }
    var onItemSelectedListener: OnItemSelectedListener? = null
}
class ArrayAdapter<T>(context: Context, resource: Int, objects: List<T>) : SpinnerAdapter {
    fun setDropDownViewResource(resource: Int) {}
}
class Spinner(context: Context) : AdapterView<SpinnerAdapter>(context) {
    var adapter: SpinnerAdapter? = null
}
class TextView(context: Context) : View(context) {
    var text: CharSequence = ""
    var textSize: Float = 0f
    val typeface: Typeface? get() = null
    fun setTypeface(typeface: Typeface?, style: Int) {}
}
EOF
cat > "$WORK/PlatformResourcesStub.kt" <<'EOF'
package android
object R {
    object layout {
        const val simple_spinner_item: Int = 0
        const val simple_spinner_dropdown_item: Int = 0
    }
}
EOF
cat > "$WORK/MaterialResourcesStub.kt" <<'EOF'
package com.google.android.material
object R { object attr { const val colorOnSurface: Int = 0 } }
EOF

# R은 aapt가 만드는 것이라 소스에 없다 — **실제 strings.xml·colors.xml에서 이름을 뽑아** 세운다
# (손으로 적으면 리소스가 늘 때 낡고, 없는 이름을 통과시켜 거짓 안심을 준다).
{
  echo "// 프로브 전용 — 실제 리소스 파일에서 이름을 뽑아 세운다."
  echo "package com.novelcharacter.app"
  echo "object R {"
  for kind in string color dimen; do
    echo "  object $kind {"
    grep -ho "<$kind name=\"[^\"]*\"" "$REPO"/app/src/main/res/values/*.xml |
      sed -E "s/<$kind name=\"([^\"]*)\"/\1/" | sort -u |
      sed 's/^/    const val /; s/$/: Int = 0/'
    echo "  }"
  done
  echo "}"
} > "$WORK/RProbe.kt"

# ── 2. 대상 — 프레임워크 스텁만으로 서는 커스텀 뷰 ──
# **`View`를 직접 상속하는 클래스는 전부 여기 있어야 한다.** 세는 법은 손으로 적는 목록이
# 아니라 실제 소스다:
#   grep -rn ") : View(" app/src/main/java --include=*.kt
# 2026.08.08(B-147)에 `RelationshipGraphView`·`EventDensityBar`가 **빠져 있던 것을 넣었다** —
# 넷 중 둘만 검사받고 있었고, 빠진 둘은 그 사실이 어디에도 드러나지 않았다(조용히 빠진다).
M="$REPO/app/src/main/java/com/novelcharacter/app"
{
  echo "$M/ui/character/SilhouetteView.kt"
  echo "$M/ui/view/GradeCutSliderView.kt"
  echo "$M/ui/graph/RelationshipGraphView.kt"
  echo "$M/ui/timeline/EventDensityBar.kt"
  echo "$M/ui/common/CappedScrollView.kt"
  # B-166 — `AppCompatImageView` 상속이라 `View` 직접 상속 넷에 안 들었고, 그래서 B-147이
  # 목록을 세울 때 **어느 로컬 검사에도 안 잡히는 유일한 뷰**로 남아 있었다. 스텁 셋
  # (Matrix·ImageView·AppCompatImageView)을 먼저 세우고 여기 넣는다 — 순서를 뒤집어
  # 등재부터 하면 프로브가 못 서는 것을 요구해 빨간불이 되고, 다음 사람이 검사를 끈다.
  echo "$M/ui/character/ZoomableImageView.kt"
  echo "$M/ui/character/ColorWheelView.kt"
  echo "$M/ui/character/ColorImageSampler.kt"
  echo "$M/ui/stats/ColorAnalysisPanel.kt"
  echo "$M/util/ExifOrientation.kt"
  echo "$M/util/ImageOrientationIo.kt"
  echo "$M/util/ImagePathMatch.kt"
  echo "$M/util/color/ColorAnalytics.kt"
  echo "$M/util/color/ColorDictionary.kt"
  echo "$M/util/color/ColorFamily.kt"
  echo "$M/util/color/ColorHarmony.kt"
  echo "$M/util/color/ColorLexicon.kt"
  echo "$M/util/color/ColorNames.kt"
  echo "$M/util/color/ColorSpace.kt"
  echo "$M/util/color/ColorSlotEdits.kt"
  echo "$M/util/color/ColorValue.kt"
  echo "$M/util/DialogScrollCap.kt"
  echo "$M/util/BodySilhouetteSpec.kt"
  echo "$M/util/BodyMeasurements.kt"
  # `data/model/DuelAxis.kt`가 이것을 참조한다. 없는 동안 이 프로브는 **가짜 오류 1건**을
  # 늘 들고 있었고(B-104 층 C 이래), 그 대가가 둘이었다 — ⓐ 읽는 사람이 절대값 0을 못 믿어
  # base 대 cur로만 볼 수 있었다 ⓑ **오류가 하나라도 있으면 코틀린 컴파일러가 코드 생성까지
  # 가지 않으므로**, 아래 "오류 0인데 클래스 파일도 0" 가드가 **영영 뜰 수 없었다**.
  # 그 가드는 2026-08-01에 실제로 겪은 함정(컴파일이 시작조차 못 했는데 0건으로 보이는 것)을
  # 막으려고 세운 것이라, 죽어 있으면 이 프로브가 자기 출력을 증명하지 못한다.
  echo "$M/util/DuelFieldLinks.kt"
  # 그 파일이 다시 이것을 참조한다(B-167 — 산출로 걸린 시스템 열을 가려내는 자리).
  # **딸린 것을 함께 넣지 않으면 바로 위 문단이 없앴다는 가짜 오류가 그대로 되살아난다** —
  # 실제로 B-167 구현 중에 이 프로브가 그 1건을 다시 냈고, 그래서 여기 등재한다.
  echo "$M/util/DuelSystemFields.kt"
  echo "$M/util/FieldValueTokenizer.kt"
  # 그 파일이 쉼표 규칙을 이것에 위임한다(B-178). 위 두 줄과 **같은 부류의 등재**다 —
  # 딸린 것을 함께 넣지 않으면 가짜 오류 1건이 되살아나고, 그러면 아래 "오류 0인데 클래스도 0"
  # 가드가 다시 죽는다(실제로 이 판에서 그 1건이 떴다).
  echo "$M/util/CsvTokens.kt"
  echo "$M/util/JsonText.kt"
  echo "$M/util/RegexCharClasses.kt"
  # `RelationshipGraphView`가 배치 계산을 이것에 위임한다(관계도 노드 상한 판). 바로 위
  # 세 줄과 **같은 부류의 등재**다 — 딸린 것을 함께 넣지 않으면 가짜 오류가 되살아나고,
  # 그러면 아래 "오류 0인데 클래스도 0" 가드가 다시 죽는다(실제로 이 판에서 2건이 떴다).
  echo "$M/util/GraphForceLayout.kt"
  ls "$M"/data/model/*.kt
  echo "$WORK/ContextStub.kt"
  echo "$WORK/ResourcesStub.kt"
  echo "$WORK/AnnotationStub.kt"
  echo "$WORK/OsStub.kt"
  echo "$WORK/UtilStub.kt"
  echo "$WORK/GraphicsStub.kt"
  echo "$WORK/ViewStub.kt"
  echo "$WORK/ScrollStub.kt"
  echo "$WORK/NestedScrollStub.kt"
  echo "$WORK/ImageViewStub.kt"
  echo "$WORK/AppCompatImageViewStub.kt"
  echo "$WORK/ToastStub.kt"
  echo "$WORK/ContextCompatStub.kt"
  echo "$WORK/TextStub.kt"
  echo "$WORK/ExifStub.kt"
  echo "$WORK/ColorAnalysisWidgetsStub.kt"
  echo "$WORK/PlatformResourcesStub.kt"
  echo "$WORK/MaterialResourcesStub.kt"
  echo "$WORK/RProbe.kt"
} > "$WORK/files.txt"

# ── 3. 컴파일 ──
# coroutines는 **컴파일 대상의** 클래스패스에도 있어야 한다(아래 컴파일러 자신의 것과 별개다) —
# `RelationshipGraphView`가 레이아웃 계산을 `CoroutineScope`로 돌린다. 없으면 그 파일이
# 미해석 참조 더미로 무너져, 정작 이 프로브가 보려던 그리기 계층이 노이즈에 묻힌다.
CP="$SP/kotlin-stdlib-2.0.21.jar:$SP/annotations-13.0.jar:$SP/out-room:$SP/gson-$GSON_VER.jar:$SP/json-20240303.jar:$SP/kotlinx-coroutines-core-jvm.jar"
# 컴파일러 **자신의** 클래스패스에도 coroutines가 있어야 한다 — 없으면 CoroutineScope
# NoClassDefFoundError로 컴파일이 시작조차 못 한다(probe_compile.sh의 같은 주석).
java -cp "$SP/kotlin-compiler-embeddable-2.0.21.jar:$SP/kotlin-stdlib-2.0.21.jar:$SP/annotations-13.0.jar:$SP/kotlinx-coroutines-core-jvm.jar:$SP/trove4j.jar" \
  org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -nowarn -no-stdlib -cp "$CP" -d "$WORK/out" "@$WORK/files.txt" 2>&1 \
  | grep -E "error:" \
  | sed "s|$REPO/||" \
  | sed -E 's/^([^:]+):[0-9]+:[0-9]+: (error: .*)$/\1| \2/' \
  | sort > "$OUT"

ERRS=$(wc -l < "$OUT")
# **`sort`이지 `sort -u`가 아니다 (B-211, 2026.08.16).** 줄 번호를 지우는 것과 겹을 접는 것은
# 다른 일인데 한 옵션에 묶여 있었다 — 접으면 키가 (파일, 문구)의 집합이라 **이미 그 문구를 든
# 파일의 새 오류가 `comm -13`에 원리적으로 안 나온다.** 이 프로브는 기준선이 0이라 **오늘은
# 접히는 것이 없지만**, 0이 깨지는 순간 그 구멍이 살아난다. 셋(이것·`probe_compile`·
# `differential_compile`)을 같은 규칙으로 두는 편이 *어느 것이 어느 규칙인가*를 안 외우게 한다.
echo "오류 ${ERRS}건(겹 포함) → $OUT"
# 오류 0을 그냥 믿지 않는다 — 컴파일이 시작조차 못 하면 출력이 비어 "0"으로 보인다
# (probe_compile.sh의 같은 주석 참조. 2026-08-01에 실제로 겪은 함정이다).
if [ "$ERRS" -eq 0 ] && [ "$(find "$WORK/out" -name '*.class' 2>/dev/null | wc -l)" -eq 0 ]; then
  echo "⚠️  오류 0인데 클래스 파일도 0이다 — 컴파일이 시작조차 못 했을 수 있다. 믿지 말 것." >&2
  exit 1
fi
