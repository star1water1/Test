plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.novelcharacter.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.novelcharacter.app"
        minSdk = 26
        targetSdk = 35
        // versionCode는 CI 빌드 번호로 단조 증가(로컬 빌드는 1). 안정 서명키와 함께
        // 덮어쓰기 업데이트가 깨지지 않도록 매 릴리스마다 반드시 올라가야 한다.
        versionCode = 1 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "1.1"
        // 계측 시험(마이그레이션 — B-9)의 러너. 없으면 `connectedAndroidTest`가
        // *"러너가 없다"*로 죽고, 그 실패는 마이그레이션이 틀린 것과 구별되지 않는다.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // 고정 서명키 — 모든 빌드(디버그 포함)가 항상 같은 인증서로 서명되어야
    // 안드로이드가 기존 설치본 위에 덮어쓰기 업데이트를 허용한다. 키가 빌드마다
    // 달라지면(러너별 자동 생성 debug.keystore) "기존 패키지와 충돌"이 발생한다.
    // 개인 사이드로드 앱이라 키/비밀번호를 저장소에 커밋한다(스토어 배포 시 재고 필요).
    signingConfigs {
        create("shared") {
            storeFile = file("signing/novelcharacter-release.jks")
            storePassword = "novelcharacter"
            keyAlias = "novelcharacter"
            keyPassword = "novelcharacter"
        }
    }

    buildTypes {
        debug {
            // CI가 디버그 APK를 만들므로 디버그도 고정 키로 서명(핵심).
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("shared")
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
    }

    ksp {
        arg("room.schemaLocation", "$projectDir/schemas")
    }

    // 산출된 스키마 JSON을 계측 시험의 **assets로 넣는다** (B-9).
    // `MigrationTestHelper`는 이 자리에서 옛 버전의 DB를 만들어 낸다 — assets에 없으면
    // 시험이 *"스키마를 못 찾았다"*로 죽고, 그때는 **마이그레이션이 틀린 것과 구별되지 않는다.**
    sourceSets {
        getByName("androidTest") {
            assets.srcDir("$projectDir/schemas")
        }
    }

    testOptions {
        unitTests {
            // 단위 테스트의 android.jar은 모든 메서드가 예외를 던지는 껍데기다.
            // 순수 로직이 진단용으로 부르는 `android.util.Log.w`(예: FormulaEvaluator의
            // 순환 참조·미존재 키 경로)까지 테스트를 깨뜨리므로 기본값 반환으로 바꾼다.
            //
            // **로컬 하네스(tools/run_jvm_tests.sh)는 이 함정을 잡지 못한다** —
            // `tools/jvm-stubs/AndroidLogStub.kt`가 Log 자리를 채워 두기 때문에 로컬은 통과하고
            // CI에서만 터진다. 순수 계층에 Log를 새로 부르는 코드를 넣을 때 기억할 것.
            isReturnDefaultValues = true
        }
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA",
                "META-INF/versions/**"
            )
        }
    }
}

dependencies {
    // AndroidX Core
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")

    // Navigation
    implementation("androidx.navigation:navigation-fragment-ktx:2.8.5")
    implementation("androidx.navigation:navigation-ui-ktx:2.8.5")

    // Room Database
    implementation("androidx.room:room-runtime:2.7.0")
    implementation("androidx.room:room-ktx:2.7.0")
    ksp("androidx.room:room-compiler:2.7.0")

    // Lifecycle (ViewModel + LiveData)
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // WorkManager (생일 알림)
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Apache POI (엑셀)
    implementation("org.apache.poi:poi:5.3.0")
    implementation("org.apache.poi:poi-ooxml:5.3.0")
    // Android에는 javax.xml.stream (StAX API)이 없어서 명시적으로 추가 필요
    implementation("javax.xml.stream:stax-api:1.0-2")
    implementation("com.fasterxml:aalto-xml:1.3.3") // 경량 StAX 구현체 (Android 호환)

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // OkHttp (AI API 호출 — BYOK 프로바이더 공통 HTTP 계층)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // ===== Ktor 서버 (PC 동반 편집 — 폰이 서버, PC 브라우저가 창구) =====
    //
    // **엔진은 CIO다.** Netty·Jetty는 안드로이드에 없는 JDK API에 의존하고, Netty 4.2는
    // D8이 API 26 미만에서 desugar하지 못하는 invoke-polymorphic 핸들을 쓴다. CIO는
    // 순수 코틀린·코루틴이라 그 둘이 다 해당되지 않는다.
    //
    // **버전이 3.0.3인 것은 코틀린 때문이다 — 올리지 말 것.** 코틀린 메타데이터는 앞으로
    // 호환되지 않으므로 라이브러리를 읽으려면 그쪽 컴파일 코틀린이 우리 것보다 낮거나 같아야
    // 한다. 이 프로젝트는 2.0.21이고(루트 build.gradle.kts), ktor가 stdlib 2.0.21에 맞춰진
    // 마지막 판이 3.0.3이다 — 3.1.0은 2.1.10, 3.6.1은 2.3.21이라 **컴파일 자체가 실패한다.**
    // 올리려면 코틀린·KSP를 함께 올리는 별개 작업이어야 하고, 그것은 Room/KSP 호환까지
    // 걸리는 일이다.
    //
    // 받아 오는 것 중 `kotlin-reflect`(≈3MB)가 가장 크고, `kotlinx-coroutines-core-jvm`은
    // 1.9.0으로 **위 coroutines-android와 같은 판**이라 충돌하지 않는다.
    //
    // `jansi`는 콘솔 ANSI 색깔용이고 네이티브 라이브러리를 품는다 — 안드로이드에서 쓸 자리가
    // 없으므로 뺀다. 런타임 스코프라 빼도 컴파일에 영향이 없다.
    implementation("io.ktor:ktor-server-core:3.0.3") {
        exclude(group = "org.fusesource.jansi", module = "jansi")
    }
    implementation("io.ktor:ktor-server-cio:3.0.3")

    // Gson (이미지 경로 JSON 처리)
    implementation("com.google.code.gson:gson:2.11.0")

    // ViewPager2
    implementation("androidx.viewpager2:viewpager2:1.1.0")

    // RecyclerView
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // CardView
    implementation("androidx.cardview:cardview:1.0.0")

    // DataStore
    implementation("androidx.datastore:datastore-preferences:1.1.2")

    // MPAndroidChart (성장 곡선 시각화)
    implementation("com.github.PhilJay:MPAndroidChart:v3.1.0")

    // ===== 단위 테스트 (순수 JVM — SDK/에뮬레이터/Robolectric 불필요) =====
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    // android.jar의 org.json 스텁 대체 — config 파싱 모델(FieldStatsConfig 등)·토크나이저 테스트용
    testImplementation("org.json:json:20240303")

    // ===== 계측 시험 (에뮬레이터 필요 — 마이그레이션을 **실제 Room**으로 밟는다, B-9) =====
    // 순수 JVM 시험과 역할이 갈린다: 그쪽은 *산수가 옳은가*를, 이쪽은 *DB가 실제로
    // 열리는가*를 본다. `tools/verify_room_migration*.py`(소스만 읽는 하네스)가 **원리적으로
    // 못 보는 것**이 이 축이다 — SQL이 문법은 맞는데 실제로는 실패하는 자리.
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.room:room-testing:2.7.0")
}

tasks.register<JavaExec>("generateBundledColorPacks") {
    group = "build setup"
    description = "Regenerates the bundled color packs from the approved color workbook."
    val source = providers.gradleProperty("colorDictionaryWorkbook")
    val output = layout.projectDirectory.file("src/main/assets/color_packs/bundled.tsv.gzip")
    val unitTest = tasks.named<Test>("testDebugUnitTest")
    dependsOn("compileDebugUnitTestKotlin", "bundleDebugClassesToRuntimeJar")
    mainClass.set("com.novelcharacter.app.util.color.BundledColorPackGenerator")
    doFirst {
        require(source.isPresent) { "Pass -PcolorDictionaryWorkbook=<path to the source workbook>" }
        classpath = project.files(unitTest.get().classpath.files)
        workingDir(rootProject.projectDir)
        args(source.get(), output.asFile.absolutePath)
    }
}
