plugins { id("com.android.application") }

android {
    namespace = "io.github.tyumint.toncardsigner"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.tyumint.toncardsigner"
        minSdk = 26
        targetSdk = 35
        versionCode = 8
        versionName = "0.2.6"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 个人自用：release 也用 debug 签名，方便直接装。要发给别人请换成自己的 keystore。
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests.isReturnDefaultValues = true }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity:1.10.1")
    // Ed25519 公钥推导/验签、PBKDF2-HMAC-SHA512（TON 助记词）
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    // 签名结果二维码（回退方案）
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
    // 仅测试用：拿 ton4j 做参考实现，交叉验证我们自己的 BOC/哈希/助记词代码
    testImplementation("org.ton.ton4j:cell:2.1.0")
    testImplementation("org.ton.ton4j:address:2.1.0")
    testImplementation("org.ton.ton4j:mnemonic:2.1.0")
}
