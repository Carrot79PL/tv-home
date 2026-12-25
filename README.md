# TV Home – launcher dla Android TV / Google TV

**PL** – Szybki ekran główny na telewizor, bez reklam, w stylu Apple TV / macOS: tapety 4K z powolnym zoomem, dock i rzędy aplikacji, „Kontynuuj oglądanie”, Centrum sterowania, pogoda, menedżer zadań, własne panele informacji o telewizorze.

Nowość w 3.6: po wyłączeniu telewizora launcher zamyka aplikacje zostawione w tle, żeby rano było więcej wolnej pamięci.

Używany na Philipsie 55OLED718 (Android 14) i Sony KD-55XD7005 (Android 9). Android 9 lub nowszy.

- Gotowy plik: `tvhome.apk` w [wydaniach](../../releases/latest). Launcher sam sprawdza aktualizacje.
- Budowanie: `./setup.sh`, potem `launcher/build-and-install.sh --build`. Ustawienia docka: `launcher/res/values/config.xml`.
- `launcher/build-and-install.sh` bez `--build` instaluje launcher na telewizorze i wyłącza ekran główny Google (odwracalnie: `pm enable`).
- Zamykanie aplikacji i część przełączników wymaga włączonego debugowania sieciowego (ADB) na telewizorze.

**EN** – A fast, ad-free home screen for Android TV / Google TV in an Apple TV / macOS style: slow-zooming 4K wallpapers, dock, continue watching, control center, weather, task manager. Since 3.6 it closes leftover background apps after the TV is switched off. Interface in Polish.

## Inne programy na TV / Related
[Menedżer plików](https://github.com/Carrot79PL/tv-menedzer-plikow) · [AirPlay na telewizor](https://github.com/Carrot79PL/tv-airplay) · [RETRO GAMES](https://github.com/Carrot79PL/tv-retro-games)

## Licencja / Licence
MIT. Projekt wyrósł z [mihirgupta0900/tv-home](https://github.com/mihirgupta0900/tv-home) (Mihir Gupta, MIT). Tapety: Wikimedia Commons, autorzy i licencje w [WALLPAPER-CREDITS.md](launcher/WALLPAPER-CREDITS.md). Czcionka Inter: SIL OFL 1.1.
