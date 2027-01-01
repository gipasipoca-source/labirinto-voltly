# Sparkle Maze

Gioco a labirinto in pixel art per Android, nato dallo sfondo del tema Pixel di [Voltly](https://github.com/gipasipoca-source/Voltly). Guidi una scintilla che mangia i puntini, carica la batteria e scappa dagli scarabei. Tredici mappe, cinque mappe giganti e un mondo aperto, italiano e inglese.

**Scarica:** l'APK è nella pagina [Releases](https://github.com/gipasipoca-source/labirinto-voltly/releases/latest). Serve Android 8 o più recente. L'app usa la rete per cercare e scaricare gli aggiornamenti da qui (il controllo automatico si spegne nelle opzioni) e, solo se entri con Google, per il salvataggio online: partita, record e premi vanno su Firebase, legati al tuo account, e si cancellano dalle opzioni.

---

A pixel-art maze game for Android, born from the background of Voltly's Pixel theme. Steer a spark that eats dots, charges the battery and runs from beetles. Thirteen maps, five giant maps and an open world, Italian and English. Get the APK from [Releases](https://github.com/gipasipoca-source/labirinto-voltly/releases/latest) (Android 8 or later). The network is used to check for and download updates from here (the automatic check can be turned off in the options) and, only if you sign in with Google, for the online save: your game, records and prizes are stored on Firebase under your account, and can be deleted from the options.

## Compilare / Build

`build.sh` crea l'APK firmato (istruzioni nel file). Il gioco è in `assets/index.html`, la parte Android in `src/`.

Ogni Release ha un tag `vX.Y` uguale a `versionName`, un solo APK e note con le sezioni `## What's new in X.Y` e `## Novità della X.Y`: l'app mostra quella nella lingua in uso.

Licenza: GPL-3.0.

Per pubblicare: si mettono in `release/` l'APK firmato e le note, poi Actions, **Pubblica versione**, Run workflow.
