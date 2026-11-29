<div align="center">

<img src="docs/banner.png" alt="AndroVault — клиент-магазин для androeed.io" width="100%" />

<br />

[![Release](https://img.shields.io/github/v/release/raiyaxkrash/androvault?style=flat-square&logo=github&label=Релиз&color=22C55E)](https://github.com/raiyaxkrash/androvault/releases/latest)
![Platform](https://img.shields.io/badge/Android-10--14%20(SDK%2034)-101317?style=flat-square&logo=android&logoColor=4ADE80)
![Installer](https://img.shields.io/badge/Installer-Root%20pm%20%7C%20Session-101317?style=flat-square)
![Size](https://img.shields.io/badge/APK-77%20%D0%9A%D0%91-0E7C5B?style=flat-square)

[Скачать APK (v1.0.0)](https://github.com/raiyaxkrash/androvault/releases/tag/v1.0.0) · [Интерфейс](#интерфейс) · [Возможности](#возможности) · [Установка и сборка](#установка-и-сборка)

</div>

<br />

<table>
  <tr>
    <td width="25%" valign="top">
      <b>⚡ Прямой парсинг без рекламы</b><br />
      <sub>Русскоязычный каталог, поиск и описания <code>androeed.io/?lang=ru</code> напрямую с получением CDN-ссылок без попандеров и баннеров.</sub>
    </td>
    <td width="25%" valign="top">
      <b>📦 Root APK / XAPK / OBB</b><br />
      <sub>Тихая установка через <code>pm install</code> и <code>pm install-create</code>, авто-распаковка Split-APK и перенос кэша в <code>Android/obb/</code>.</sub>
    </td>
    <td width="25%" valign="top">
      <b>🔄 Оригинал ↔ Мод без потери кэша</b><br />
      <sub>При конфликте подписей сохраняет уже скачанный архив и предлагает заменить старую версию в 1 тап без повторной загрузки.</sub>
    </td>
    <td width="25%" valign="top">
      <b>🏝 Dynamic Island загрузчик</b><br />
      <sub>Центральная плашка показывает прогресс с кольцевым индикатором и скоростью, а в простое не тратит ресурсы GPU.</sub>
    </td>
  </tr>
</table>

---

## Интерфейс

<p align="center">
  <img src="docs/screenshots/tab1_home.png" alt="AndroVault — Витрина и Dynamic Island" width="100%" />
</p>
<p align="center"><sub><b>Витрина</b> — плавающий HUD-док, центральная плашка Dynamic Island, слайдер сборок (<i>Оригинал / Verified Mod / Community</i>), скриншоты и избранное</sub></p>

<table>
  <tr>
    <td width="50%" valign="top">
      <img src="docs/screenshots/tab2_detail.png" alt="Карточка игры" />
      <p align="center"><sub><b>Карточка игры</b> — русская сводка версии, галерея скриншотов с лайтбоксом, автор и список доступных сборок</sub></p>
    </td>
    <td width="50%" valign="top">
      <img src="docs/screenshots/tab3_games.png" alt="Каталог игр" />
      <p align="center"><sub><b>Каталог игр</b> — плотная витрина с обложками, мгновенной фильтрацией (<i>Оригинал / С модами / Избранное</i>) и поиском</sub></p>
    </td>
  </tr>
</table>

---

## Возможности

| Модуль | Как устроен |
| :--- | :--- |
| **Каталог и поиск** | Прямой разбор SSR HTML (`/?lang=ru`, `/games`, `/apps`, `/mods`, `/search?q=...`) через `AndroeedParser.java` |
| **Резолвер CDN** | Читает `/download?id=...` и переходит по 302-редиректу `/go?t=...` к прямому файлу `.apk` / `.xapk` |
| **Root-установщик** | `su -c`: одиночный `pm install -r -d`, сессия Split-APK `pm install-create/write/commit`, копирование OBB |
| **Работа без Root** | Автоматический fallback на системный Android `PackageInstaller` (`Session`) со стандартным окном подтверждения |
| **Замена подписи** | При `INSTALL_FAILED_UPDATE_INCOMPATIBLE` сохраняет архив в кэше и в 1 клик сносит старую подпись + ставит новую |
| **Библиотека** | Сканирует установленные пакеты через `PackageManager`, сопоставляет с каталогом и проверяет обновления в 4 потока |

---

## Установка и сборка

> Рекомендуется устройство с **Magisk (root)** для тихой установки APK и авто-распаковки XAPK/OBB (обычные APK ставятся и без root через `PackageInstaller`).

### Готовый APK
Скачайте [AndroVault-v1.0.0.apk](https://github.com/raiyaxkrash/androvault/releases/tag/v1.0.0) и установите на планшет или смартфон. При первом запросе root подтвердите разрешение в **Magisk**.

### Сборка из исходников (Windows, JDK 17 + Android SDK 34)
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\build.ps1
adb install -r .\AndroVault-v1.0.0.apk
```

### Структура проекта
```text
androvault/
├── AndroidManifest.xml
├── build.ps1                                 # aapt2 -> javac 11 -> d8 -> zipalign -> apksigner
├── assets/index.html                         # Витрина, анимации, Dynamic Island и UI библиотеки
├── res/                                      # Адаптивная иконка и edge-to-edge тема
├── src/com/digma/androvault/
│   ├── MainActivity.java                     # WebView-оболочка, PackageInstaller receiver и VaultBridge
│   ├── AndroeedParser.java                   # Парсер каталога, карточек, сборок и CDN-редиректов
│   ├── DownloadInstallManager.java           # Загрузчик, распаковщик XAPK/OBB и восстановление подписи
│   ├── PackageTracker.java                   # Учёт установленных пакетов (PackageManager)
│   └── RootHelper.java                       # su-обёртка для pm install / split-session / uninstall
└── docs/
    ├── banner.png                            # Верхняя плашка README
    └── screenshots/                          # Живые скриншоты с планшета
```
