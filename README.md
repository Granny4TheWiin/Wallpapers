# Wallpapers

Adds a folder of your own pictures, videos and GIFs as a collection in **Wallpaper & style** on GrapheneOS and other Android 12+ phones. Videos and GIFs become live wallpapers. No internet permission, no tracking.

<p>
  <img src="screenshots/wallpaper-style-collections.jpg" width="180" alt="Wallpapers in Wallpaper & style">
  <img src="screenshots/wallpapers-gallery.jpg" width="180" alt="Folder gallery">
  <img src="screenshots/wallpapers-change-folder.jpg" width="180" alt="Change folder">
  <img src="screenshots/wallpaper-preview.jpg" width="180" alt="Wallpaper preview">
</p>

## How it works

1. Install the APK from [Releases](../../releases).
2. Open **Wallpaper & style** → **Collections** and tap the **Wallpapers** tile.
3. Pick a folder of images, videos or GIFs.
4. Tap one to preview it. Drag and pinch to frame it, then tap **Set wallpaper**.

Tap **Change folder** to switch folders. The app only reads the folder you pick.

## Live wallpapers

Videos and GIFs play in the gallery with a ▶ badge. After framing one, **Set wallpaper** opens Android's live wallpaper screen, where you choose home screen, lock screen or both.

- Plays muted and looping, and pauses while it isn't on screen.
- Home and lock screens can each have their own video (Android 14+).
- The system colours (Material You) follow the framed part of the video.
- The chosen file is copied into the app, so it keeps playing if you move it or change folders.

## Build

```
./gradlew assembleRelease
```

## License

[GPL-3.0](LICENSE): you can use, change and share it freely, but changed versions you share must stay open source under the same license.
