# Koran

قرآن كريم

# القرآن الكريم — مشروع أندرويد (بصوت إسلام صبحي، أوفلاين بالكامل)

مشروع تطبيق أندرويد مستقل للقرآن الكريم بتصميم **«النسخة المتقنة»**، يعمل **100% بدون إنترنت** ويضم:
- جميع **صفحات المصحف الـ 604** بدقة `WebP lossless` مضغوطة (مع الإبقاء على الفاتحة وص2 بألوانهما الأصلية).
- جميع **السور الـ 114** بصوت **إسلام صبحي** بصيغة `Opus 16k VBR (.ogg)` نقية بجيل تحويل واحد من المصدر الأصلي مع توقيتات وتظليل جميع **الآيات الـ 6,236**.
- قراءة مصحف بطابع **ورق مضغوط ومتراصّ** مع شريط سحب سريع للصفحات، و**مشغّل تلاوة موسّع** (موجة صوتية تفاعلية، تحكم في السرعة، التكرار، ومؤقت النوم)، و**خريطة ختمة تفاعلية للأجزاء الـ 30**.
- السحب يميناً/يساراً للتقليب من أي موضع فوق الصفحة، النقر الدقيق على أي آية للاستماع إليها، البحث العربي أوفلاين، العلامات وتقدّم الختمة، وتصميم ورقي عاجي موحّد ثابت (`#FAF6EE`) بدون ثيمات، مع خط **Thmanyah Sans** المدمج (`Regular` و`Medium` و`Bold`) للواجهة إلى جانب `IBM Plex Sans Arabic` و`AmiriQuran`.

> **ملاحظة:** تم استبعاد ملفات الـ `APK` الجاهزة، ومكتبات `node_modules/`، ومخرجات البناء، ومفاتيح التوقيع الخاصة (`keystore/` و`signing.properties`) من هذه الحزمة لتبقى نظيفة وآمنة.

## بنية المشروع

```text
quran-android/
├── web/                  # واجهة React + TypeScript + CSS + خطوط Thmanyah Sans وIBM Plex Sans Arabic + اختبارات Node
├── android/              # مشروع Android Gradle (Java) + خادم محلي 127.0.0.1 + الأصول المدمجة
│   └── app/src/main/assets/
│       ├── data/reader.json
│       ├── assets/pages/             # 604 صفحة WebP
│       ├── assets/audio/islam-sobhi/ # 114 سورة Opus 16k نقية (.ogg)
│       ├── assets/fonts/             # 4 أوزان IBM Plex Sans Arabic (.ttf) + 3 أوزان Thmanyah Sans (.otf)
│       └── assets/AmiriQuran-Regular.ttf
└── scripts/              # سكربتات الضغط والمزامنة والاختبار والحزم
```

## طريقة البناء والتشغيل

### المتطلبات
- `Node.js` (20 أو أحدث) و`npm`
- `JDK 21` + `Android SDK` (`platforms;android-35` و`build-tools;35.0.0`) + `Gradle 8.11.1`

### 1) تثبيت الحزم وبناء واختبار الواجهة
```bash
cd web
npm ci
npm run typecheck
npm run build
npm test
```
ثم انسخ مخرجات الويب إلى أصول أندرويد:
```bash
mkdir -p ../android/app/src/main/assets/web
cp dist/index.html dist/app.js ../android/app/src/main/assets/web/
```

### 2) إعداد توقيع الإطلاق (`Release`)
أنشئ مفتاح التوقيع الخاص بك محلياً (لا يُشارك مع المشروع):
```bash
mkdir -p keystore
keytool -genkeypair -v -storetype PKCS12 \
  -keystore keystore/quran-release.jks \
  -alias quran -keyalg RSA -keysize 2048 -validity 10000
```
ثم أنشئ ملف `keystore/signing.properties`:
```properties
storeFile=quran-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=quran
keyPassword=YOUR_KEY_PASSWORD
```

### 3) تشغيل الاختبارات وبناء `APK`
```bash
cd android
gradle --no-daemon :app:testDebugUnitTest :app:assembleRelease
```
أو لبناء نسخة تصحيح بدون مفتاح إطلاق:
```bash
cd android
gradle --no-daemon :app:assembleDebug
```
