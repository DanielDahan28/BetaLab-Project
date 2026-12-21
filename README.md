# BetaLab — Android Climbing Route Logger & Beta Simulator

אפליקציית אנדרואיד (Kotlin + Jetpack Compose + Material 3) לתיעוד מסלולי טיפוס, סימון תבליטי אחיזות, הדמיית מנחי גוף עם 2-Bone IK וניתוח וידאו בהילוך איטי.

## איך מפיקים APK אוטומטית דרך GitHub Actions (ללא התקנת Android Studio)
1. צור Repository חדש ב-GitHub (ציבורי או פרטי).
2. חלץ את קבצי הפרויקט ודחוף אותם לענף `main` (כולל התיקייה הנסתרת `.github/workflows/build-apk.yml`).
3. היכנס ללשונית **Actions** ב-GitHub — הבנייה **Build BetaLab Debug APK** תרוץ אוטומטית (או לחץ **Run workflow**).
4. בסיום הבנייה (2–4 דקות), גלול למטה לאזור **Artifacts** והורד את `BetaLab-debug-apk`.
5. חלץ את ה-ZIP, העבר את `app-debug.apk` לטלפון האנדרואיד והתקן.
