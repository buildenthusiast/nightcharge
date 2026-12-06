# BE Solar (NightCharge)

Android приложение от **Build Enthusiast** (семейство BE), което планира нощното зареждане на батерията на Deye
инвертор според тарифата и прогнозата за слънце (Open-Meteo). Програмата за Windows е в `desktop/`.

## Компилация и издания

Всяко качване в `main` се компилира от GitHub Actions: APK за директна инсталация и AAB за Google Play Console.
Изданията са с таг `android-v1.2.N`.

За подписани издания добави в GitHub секретите на хранилището (Settings → Secrets and variables → Actions):

| Секрет | Стойност |
| --- | --- |
| `KEYSTORE_BASE64` | файлът с ключа (`.jks`), кодиран в base64 |
| `KEYSTORE_PASSWORD` | паролата на ключа |
| `KEY_ALIAS` | псевдонимът на ключа (по подразбиране `besolar`) |

Ключ се прави веднъж така и се пази на сигурно място:

```
keytool -genkeypair -v -keystore besolar.jks -alias besolar -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 besolar.jks
```

В Google Play включи Play App Signing: този ключ става ключ за качване, а Google подписва версията за потребителите.
Без секретите компилацията минава с debug ключ, но не се прави издание.
