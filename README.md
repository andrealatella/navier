# Navier

Navier è un'app Android, per telefono e tablet, di supporto allo storm chasing in
Italia. Mostra radar e fulmini dal vivo, riconosce le celle temporalesche, ne stima la
direzione, avvisa a voce quando la situazione diventa pericolosa e calcola la strada.

Tutto gira sul dispositivo: non servono un server né un computer.

> Navier è uno strumento amatoriale. Non sostituisce i bollettini ufficiali né il
> giudizio di chi è sul posto. Chi guida non deve usare lo schermo. In emergenza
> chiamare il 112.

## Cosa fa

- **Radar** della Protezione Civile, aggiornato ogni 5 minuti, con cronologia da
  scorrere o animare. Se il dato è vecchio passa a RainViewer.
- **Fulmini** in tempo reale da Blitzortung, con riconoscimento degli aumenti improvvisi
  di attività.
- **Celle**: intensità, estensione, direzione, coni di previsione a 30 e 60 minuti,
  tempo di arrivo e un indice di gravità da 0 a 100. Segnala anche un comportamento
  *compatibile* con una supercella; è una stima, perché il radar usato non misura la
  rotazione.
- **Allarmi** per fulmini vicini, cella in arrivo o già sopra, grandine, nubifragio e dati
  non aggiornati. Seguono regole fisse, non dipendono dall'AI e vengono letti a voce.
- **Caccia**: la mappa segue il movimento e un quadrante mostra da che lato cadono i
  fulmini, la distanza del più vicino e la posizione dell'obiettivo. Gli allarmi restano
  attivi anche con un'altra app in primo piano.
- **Percorsi** verso il fianco di una cella o verso un punto, con avviso se la strada
  attraversa una traiettoria prevista. La navigazione si apre in Google Maps.
- **Previsione**: CAPE e shear del modello ICON-2I, allerte della Protezione Civile e
  mappa PRETEMP.
- **Co-pilota**, facoltativo: risponde a domande scritte o a voce sui dati presenti sulla
  mappa. Richiede una chiave Gemini.
- **Diario**: registrazione delle sessioni, replay sulla mappa e rapporto finale.
  L'archivio radar permette di rivedere i temporali passati.
- **Mappe offline** per le zone senza copertura.

## Uso

Al primo avvio l'app chiede la posizione e le notifiche. Entrambe si possono negare: la
posizione si imposta anche a mano, tenendo premuto sulla mappa e scegliendo *Sono qui*.

| Gesto | Effetto |
| --- | --- |
| Tocco su una cella | Apre i dettagli e permette di seguirla |
| Pressione prolungata | Imposta la posizione o calcola un percorso |
| Trascinamento sulla barra del tempo | Scorre le immagini radar |
| Pulsante bianco con la freccia | Avvia la modalità caccia |
| Tocco sul logo | Apre le impostazioni e lo stato delle fonti |

Nelle impostazioni si possono aggiungere due chiavi, entrambe facoltative:

- **Gemini**, per il co-pilota ([Google AI Studio](https://aistudio.google.com/apikey));
- **OpenRouteService**, in alternativa al servizio pubblico OSRM.

Le chiavi sono cifrate con Android Keystore ed escluse dai backup.

## Compilazione

Servono JDK 17 o successivo e Android SDK 37.

```
./gradlew assembleRelease
```

Gli APK, uno per architettura, si trovano in `app/build/outputs/apk/release/`. Per quasi
tutti i dispositivi recenti quello giusto è `arm64-v8a`.

Per eseguire i test:

```
./gradlew testDebugUnitTest
```

L'app funziona da Android 10. L'effetto vetro completo richiede Android 13; sulle
versioni precedenti i pannelli sono più semplici o opachi.

## Struttura

```
app/src/main/kotlin/com/navier/app/
  core/      modelli, soglie, preferenze
  geo/       geometria, proiezioni, lettura GeoTIFF
  source/    radar, fulmini, modello, allerte, PRETEMP
  engine/    tracciamento delle celle, fulmini, allarmi
  route/     punti di intercetto e percorsi
  copilot/   dialogo con Gemini
  voice/     sintesi e riconoscimento vocale
  session/   registrazione, replay, rapporto
  device/    posizione, rete, servizio in primo piano, mappe offline
  ui/        interfaccia Compose e mappa
```

Le soglie degli allarmi sono raccolte in `core/Config.kt`.

## Dati e privacy

L'app non ha account, statistiche o pubblicità. La posizione esce dal dispositivo solo
come punto di partenza per il servizio di percorsi e, se il co-pilota è attivo, nelle
richieste a Gemini. Il riconoscimento vocale usa il servizio impostato nel sistema.

| Dato | Fonte |
| --- | --- |
| Radar, grandine, pioggia, allerte | Dipartimento della Protezione Civile |
| Radar di riserva | RainViewer |
| Fulmini | Blitzortung.org e contributori |
| CAPE e shear | ItaliaMeteo ICON-2I, tramite Open-Meteo |
| Previsione dei temporali | PRETEMP |
| Percorsi | OSRM, OpenRouteService |
| Mappa | OpenStreetMap, OpenMapTiles, OpenFreeMap, Mapzen |
| Satellite | Sentinel-2 cloudless di EOX, dati Copernicus 2016 |

Ogni fonte ha le proprie condizioni d'uso. I dati di Blitzortung, in particolare, non
sono destinati a usi commerciali.

## Licenza

MIT, vedi [LICENSE](LICENSE). Il carattere Outfit è distribuito con licenza OFL e le
icone Lucide con licenza ISC; i testi sono in `app/src/main/assets/licenses/`.
