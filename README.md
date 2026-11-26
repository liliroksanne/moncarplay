# Mon para estéreo Android

Mon es un copiloto con chat local, avatar Matrix y reproductor de MP3. En horizontal, la música queda a la izquierda y el avatar a la derecha. El botón grande **Hablar**, en el panel izquierdo, transcribe una frase y la envía al chat. **Voz de Mon** activa la respuesta hablada. Ambos usan los servicios instalados en el equipo y funcionan en español cuando esos servicios están disponibles.

## Pasar rolas por Bluetooth

1. Vincula tu celular Android y el estéreo desde los ajustes de Bluetooth. El estéreo debe admitir la recepción de archivos por Bluetooth.
2. Desde la app Archivos del celular, selecciona uno o varios MP3 y usa **Compartir → Bluetooth**. Elige el nombre del estéreo y acepta la transferencia en la pantalla.
3. En Mon, pulsa **Agregar MP3** y busca los archivos recibidos. También puedes seleccionarlos en la app Archivos del estéreo y usar **Compartir → Mon**, si el gestor muestra esa opción.

Mon copia las pistas a su carpeta interna `rolas`. Puedes quitar la copia de la carpeta Bluetooth o desconectar la USB después de importar. La app conserva la biblioteca y evita añadir archivos idénticos dos veces.

Abre **Biblioteca** para elegir un género o ver todas las rolas. Mon lee la etiqueta de género del MP3. Con **Editar género** puedes corregirla o asignarle una a una pista que aparece en **Sin género**. Al seleccionar una pista desde un género, anterior y siguiente recorren ese grupo. La música se pausa al salir de la app.

Prueba «qué onda», «quién eres», «cuéntame un chiste», «modo turbo», «pon una rola», «pausa» y «siguiente rola».

## Fondo de la canción

Mon usa la portada incluida en el archivo y, si falta, busca por título y artista en MusicBrainz y Cover Art Archive. La portada se muestra en negro y violeta detrás de los controles de música del panel izquierdo. Si no hay coincidencia, queda el fondo Matrix original.

## Sincronización con Google Drive

Mon revisa la carpeta pública `musica` con conexión a Internet. Android programa una revisión periódica cada 15 minutos, sujeta a la disponibilidad de conexión y a las reglas de batería del equipo. Al iniciar Mon se encola una revisión adicional en segundo plano, sin esperar el intervalo. Si el equipo está sin conexión, Android espera hasta que vuelva la red.

Las pistas nuevas quedan disponibles sin conexión en **Biblioteca**. Mon evita guardar copias idénticas y conserva las pistas locales si se eliminan de Drive. Busca también en subcarpetas públicas. Para pedir una grabación concreta, di «descárgame la de…» o «bájame…» y el nombre tal como aparece en Drive. Di «descarga todas» para revisar la carpeta en ese momento.
## Voz y uso como pantalla de inicio

Hablar usa el reconocedor de Android si está disponible. Si falta o no funciona, Mon incluye un modelo Vosk de español y lo prepara fuera del hilo de interfaz al usar el micrófono. La sesión libera el modelo al terminar para ahorrar RAM. La salida hablada usa el motor TTS instalado. Mon prefiere una voz femenina en español cuando el motor permite identificarla.

La barra **VOL** ajusta solo la música de Mon. Mientras habla el chatbot, el reproductor baja al 18 % del nivel elegido y luego vuelve a ese nivel. **ALEATORIO** mezcla las rolas de la categoría activa.

Para iniciar Mon con el estéreo, abre **Inicio Android** y elige Mon como pantalla de inicio. Durante el arranque, pulsa **Recuperar inicio** tres veces para quitar Mon de las opciones de inicio y abrir la selección de Android. La pantalla de recuperación se ejecuta en un proceso independiente del reproductor. En el tablero, la secuencia normal para salir es **Hablar × 3 → Play**.

## Noticias, clima y género

Con la app abierta y la voz activada, Mon puede intercalar una frase cada 17 minutos. Con Internet, también puede resumir titulares de BBC Mundo o decir el clima de la última ciudad consultada. Prueba «noticias» o «clima en Puebla». No usa GPS.

Las portadas se buscan en MusicBrainz y Cover Art Archive. Si no hay portada, Mon puede usar una imagen relacionada del artista en Wikimedia Commons. El panel usa un fondo violeta cuando no hay una imagen verificable. Mon busca el género de la pista que suena si aparece como **Sin género**, y conserva los géneros escritos por el usuario.

## Datos de la canción y ecualizador

Mientras se reproduce música, Mon intenta contar un dato verificado de MusicBrainz cada minuto en modo de prueba, si tiene Internet y está abierta. También acepta «dame un facto de la rola». El teclado queda oculto hasta pulsar **Escribir**.

Pulsa **EQ** en el reproductor para elegir Plano, Rock, High Energy, Synth Dark, Graves o Voces. **Elegir voz** permite probar y guardar una voz de español del motor instalado.

## Compilación

Abre el proyecto en Android Studio y usa **Build → Generate App Bundles or APKs → Generate APKs**. La APK de depuración se genera en `app/build/outputs/apk/debug/`. La aplicación requiere Android 8.1 o posterior.
