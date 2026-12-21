# Navier

Navier è un'app Android, per telefono e tablet, di supporto allo storm chasing in
Italia. Mostra radar e fulmini dal vivo, riconosce le celle temporalesche, ne stima la
direzione, avvisa a voce quando la situazione diventa pericolosa e calcola la strada.

Tutto gira sul dispositivo: non servono un server né un computer.

> Navier è uno strumento amatoriale. Non sostituisce i bollettini ufficiali né il
> giudizio di chi è sul posto. Chi guida non deve usare lo schermo. In emergenza
> chiamare il 112.

![Navier su telefono: mappa con le celle attive, dettaglio di una possibile supercella, riquadro sopra Google Maps e co-pilota](docs/np.jpg)

![Navier su tablet: elenco delle celle accanto alla mappa, e Navier affiancato a Google Maps](docs/nt.jpg)

*Nelle immagini i temporali, i fulmini e le risposte del co-pilota sono simulati.*

## Installazione

[![Scarica Navier per Android](https://img.shields.io/badge/Scarica_per_Android-27408F?style=for-the-badge&logo=android&logoColor=white)](https://github.com/andrealatella/navier/releases/latest)

Serve Android 10 o successivo. Dal telefono scarica il file che termina con
`arm64-v8a.apk`, adatto a quasi tutti i dispositivi recenti, aprilo e, se Android lo
chiede, consenti l'installazione da questa fonte. Gli aggiornamenti si installano sopra
la versione precedente, senza perdere impostazioni e diario.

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
  attivi anche con un'altra app in primo piano. Chiudere Navier dalle app recenti ferma
  caccia e registrazione; con *Resta attivo in background*, nelle impostazioni, continuano
  finché non si terminano dalla notifica.
- **Percorsi** verso il fianco di una cella o verso un punto, ricalcolati a ogni nuova
  immagine radar. Se la strada incontra un temporale, Navier cerca un giro più sicuro; se
  non lo trova, lo segnala.
- **Punto di osservazione**: se colline o montagne coprono la cella dal punto di
  intercetto, Navier ne cerca uno più aperto lungo le strade vicine, senza avvicinarsi di
  più al nucleo e con al massimo 12 minuti in più.
- **Google Maps** fa da navigatore e Navier gli aggiorna la meta mentre la cella si
  sposta.
- **Previsione**: CAPE e shear del modello ICON-2I, allerte della Protezione Civile e
  mappa PRETEMP.
- **Co-pilota**, facoltativo: risponde a domande scritte o a voce sui dati presenti sulla
  mappa. Richiede una chiave Gemini.
- **Diario**: registrazione delle sessioni, replay sulla mappa e rapporto finale.
  L'archivio radar permette di rivedere i temporali passati.
- **Mappe offline** per le zone senza copertura.

## Test reali

![Risultati dei test di Navier su 15 temporali reali del 2026 in Italia](docs/backtests.png)

Il motore di Navier è stato provato su 15 temporali reali del 2026 in Italia (1.419
immagini radar della Protezione Civile e dati storici ICON-2I), verificando punti di
osservazione, deviazioni e vie di fuga rispetto a quanto accaduto poi sul radar. I
fulmini, non disponibili in archivio, sono stati simulati.

## Uso

Al primo avvio l'app chiede la posizione, le notifiche e il permesso di comparire sopra
Google Maps. Si possono negare tutti: la posizione si imposta anche a mano, tenendo
premuto sulla mappa e scegliendo *Sono qui*.

| Gesto | Effetto |
| --- | --- |
| Tocco su una cella | Apre i dettagli e permette di seguirla |
| Pressione prolungata | Imposta la posizione o calcola un percorso |
| Trascinamento sulla barra del tempo | Scorre le immagini radar |
| Pulsante bianco con la freccia | Avvia la modalità caccia |
| Tocco sul logo | Apre le impostazioni e lo stato delle fonti |

### Con Google Maps

Dopo aver scelto una cella o un punto, **Parti** apre Maps già in navigazione. Da quel
momento:

- la meta cambia se si è spostata di almeno 3 km, al massimo ogni 10 minuti e mai negli
  ultimi minuti di strada. Un temporale sul percorso può anticipare il cambio;
- prima di ogni cambio Navier spiega a voce il motivo e lascia 10 secondi per annullare.
  Dalle impostazioni si può scegliere di confermare ogni volta con un tocco;
- un riquadro sopra Maps mostra la minimappa radar, la cella, il fulmine più vicino e il
  microfono del co-pilota. Si trascina, si riduce e con un tocco riporta a Navier;
- sugli schermi grandi Navier e Maps si aprono fianco a fianco, senza riquadro. La
  disposizione si può cambiare nelle impostazioni.

Il riquadro e il cambio automatico richiedono il permesso *Mostra sopra altre app*. Senza,
ogni cambio si conferma dalla notifica.

Se Android blocca la voce perché l'app non viene dal Play Store, va sbloccata dalle
informazioni dell'app: menu in alto a destra, *Consenti impostazioni con limitazioni*.

La vista è calcolata dalle sole quote del terreno: alberi ed edifici non sono considerati.
Un punto aperto è anche esposto: con fulmini vicini si resta in auto o ci si sposta.

Le strade sono controllate sul percorso calcolato da Navier. Maps può sceglierne uno
diverso, per esempio per il traffico: il controllo riduce il rischio, non lo esclude.

### Chiavi facoltative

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
  geo/       geometria, proiezioni, lettura GeoTIFF, rilievo
  source/    radar, fulmini, modello, allerte, PRETEMP, quote
  engine/    tracciamento delle celle, fulmini, allarmi
  route/     punti di intercetto e di osservazione, percorsi, pericoli sulla strada, cambi di meta
  copilot/   dialogo con Gemini
  voice/     sintesi e riconoscimento vocale
  session/   registrazione, replay, rapporto
  device/    posizione, rete, servizio in primo piano, Google Maps, mappe offline
  ui/        interfaccia Compose, mappa e riquadro sopra Maps
```

Le soglie degli allarmi e dei cambi di meta sono raccolte in `core/Config.kt`.

## Dati e privacy

L'app non ha account, statistiche o pubblicità. La posizione esce dal dispositivo solo
come punto di partenza per il servizio di percorsi e, se il co-pilota è attivo, nelle
richieste a Gemini. A Google Maps Navier passa solo la meta e l'eventuale tappa. Il
microfono si attiva solo toccando il suo pulsante. Il riconoscimento vocale usa il
servizio impostato nel sistema.

| Dato | Fonte |
| --- | --- |
| Radar, grandine, pioggia, allerte | Dipartimento della Protezione Civile |
| Radar di riserva | RainViewer |
| Fulmini | Blitzortung.org e contributori |
| CAPE e shear | ItaliaMeteo ICON-2I, tramite Open-Meteo |
| Previsione dei temporali | PRETEMP |
| Percorsi | OSRM, OpenRouteService |
| Mappa | OpenStreetMap, OpenMapTiles, OpenFreeMap |
| Rilievo e quote | Mapzen, Terrain Tiles su AWS |
| Satellite | Sentinel-2 cloudless di EOX, dati Copernicus 2016 |

Ogni fonte ha le proprie condizioni d'uso. I dati di Blitzortung, in particolare, non
sono destinati a usi commerciali.

## Licenza

MIT, vedi [LICENSE](LICENSE). Il carattere Outfit è distribuito con licenza OFL e le
icone Lucide con licenza ISC; i testi sono in `app/src/main/assets/licenses/`.
