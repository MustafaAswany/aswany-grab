# Aswany Downloader

تطبيق أندرويد شخصي لتحميل الفيديو والصوت والصور من يوتيوب وإنستجرام وفيسبوك وبنترست وتيك توك وX ومئات المواقع التانية.

- الزق اللينك أو شاركه من أي تطبيق ← اختار **فيديو** (بالجودة) أو **صوت** (MP3 / M4A) أو **صور**.
- بوستات الصور كمان: فيسبوك (وكروت الإعلانات)، إنستجرام، X، TikTok، Pinterest. كل صور البوست بأكبر حجم متاح.
- الملفات بتتحفظ في الاستوديو (`Movies/Aswany Downloader`, `Pictures/Aswany Downloader`) والموسيقى (`Music/Aswany Downloader`).
- محرر فيديو: قص وتقسيم ودمج، صور ونصوص فوق الفيديو، أغاني، سرعة، فلاتر، انتقالات ومقاسات.
- تسجيل دخول اختياري للمحتوى الخاص.
- المحرك (yt-dlp) بيتحدث لوحده كل يوم، والتطبيق بيدوّر على تحديثات من هنا.

## لو لينك مش بيتحمّل
دوس **انسخ تفاصيل المشكلة** في التطبيق. وللتجربة من هنا: Actions ← Check links ← Run workflow، وحط اللينك.
`app/src/main/assets/addon/aswany.py` هي الإضافة اللي بتجيب الصور، و`scripts/test-addon.py` بيختبرها قبل كل إصدار.

## التثبيت
من صفحة [Releases](../../releases/latest) نزّل ملف `arm64-v8a` (أغلب الموبايلات) وثبّته.

مبني على [yt-dlp](https://github.com/yt-dlp/yt-dlp) و [youtubedl-android](https://github.com/yausername/youtubedl-android).
المحرر مبني على [AndroidX Media3](https://github.com/androidx/media)، والخطوط العربية مرخّصة بـ SIL Open Font License.
