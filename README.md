<p align="center">
  <img src="app/src/main/res/drawable-nodpi/ic_launcher_foreground.png" alt="Purrint logo" width="144" />
</p>

<h1 align="center">Purrint</h1>

<p align="center"><em>Tiny thermal printing, purr-fectly simple.</em></p>

A small Android app that prints text and images to an ESC/POS thermal receipt printer over
Bluetooth or USB (OTG).

The printing core is ported from Stokancil's receipt printing (`Stokancil-Android/.../print`), keeping
the parts proven on real hardware: 24-row banded `GS v 0` raster images, 256-byte/100ms raster pacing,
the recovery reset between image and text, and one retry with a fresh connection.

## Features

- **Printer**: Bluetooth (paired devices) or USB, 58mm or 80mm paper, collapsible summary bar once set
  up, connection test and a test page with a width ruler.
- **Image**: pick from the gallery, set its width as a share of the roll, adjust Lighter ↔ Darker
  tone, rotate 90°, threshold (logos, text) or Floyd-Steinberg dither (photos). The preview is the
  exact one-bit raster that will print. Transparent PNGs print on white rather than as black blocks.
- **Text**: left/center/right, bold, normal/tall/wide/large, CP437 encoding so accented letters print.
- **QR Code**: paste any URL, Wi-Fi login, or payment link to print a crisp raster QR code with a
  live one-bit preview (works even on printers with buggy native QR commands).
- **Copies & Feed**: print 1×, 2×, or 3× copies in one tap, feed blank paper for clean tearing, and
  optionally cut at the end (ignored by printers without a cutter).
- **Share to print**: share text or an image from any app to Purrint.

## Build

```
gradlew.bat assembleDebug
gradlew.bat testDebugUnitTest
```

Needs JDK 17+ (`JAVA_HOME`) and the Android SDK (`local.properties` → `sdk.dir`). APK lands in
`app/build/outputs/apk/debug/`.

## Layout

| File | Role |
| --- | --- |
| `print/EscPos.kt` | Command bytes, text styles, banded raster encoder |
| `print/ImageRaster.kt` | Scale, rotate, flatten alpha, tone adjust, threshold or dither to one bit |
| `print/QrCode.kt` | Integer-scaled one-bit QR code raster renderer |
| `print/PrintText.kt` | CRLF line endings, CP437 encoding |
| `print/PrinterService.kt` | Paced job sequencing, retry, permissions |
| `print/PrinterTransport.kt`, `UsbPrinters.kt` | Bluetooth SPP and USB bulk transports |
| `MainActivity.kt` | The single screen |
