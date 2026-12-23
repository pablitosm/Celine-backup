# Celine-backup

Mod de Fabric para servidores (Minecraft 26.4.1, Java 25) que hace copias del mundo, solo y cuando se lo pides,
y permite volver a ellas. Es un mod aparte de [Celine](https://celine.hinata.es) y no lo necesita. Si usas la web de Celine,
las copias se manejan desde allí.

## Instalar

Copia `celine-backup-0.1.0.jar` en la carpeta `mods` del servidor y reinícialo. No necesita Fabric API y los
jugadores no instalan nada. Desde ese momento hace una copia cada hora si alguien ha jugado, y guarda las 10 últimas.

## Verlo en la web de Celine

El mod se conecta él solo a la web, con el mismo archivo que usa el mod Celine: `config/celine-panel.json`.
Si ya lo tienes, no hay que hacer nada más. Si no, créalo:

    {"address": "127.0.0.1:8092", "key": "<lo que hay en server.key, en la carpeta de datos de Celine>"}

Cada mod tiene su conexión, así que funciona con el mod Celine o sin él. Con una web anterior a esta función, las
copias se hacen igual, pero no se ven allí. Desde esa conexión solo se puede usar `/backup`.

## Comandos (administradores y consola)

| Comando | Qué hace |
|---|---|
| `/backup` | Cómo está todo: qué hace ahora, cuándo toca la próxima y si algo ha fallado |
| `/backup start [nota]` | Hace una copia ahora. La nota queda en el nombre |
| `/backup list` | Las copias que hay |
| `/backup cancel` | Para la copia, o la vuelta a una copia mientras el servidor no se haya cerrado |
| `/backup delete <copia>` | Borra una copia * |
| `/backup restore <copia>` | Vuelve a una copia * |
| `/backup set interval <minutos>` | Cada cuánto se copia. 0: solo cuando se pide * |
| `/backup set keep <n>`, `days <n>`, `gb <n>` | Cuántas copias automáticas se guardan, de cuántos días y cuánto ocupan. 0: sin límite * |
| `/backup set onlyifplayed <true o false>` | Si se salta la copia cuando nadie ha jugado * |
| `/backup set dimension <true o false> <dimensión>` | Si se copia una dimensión * |
| `/backup reload` | Vuelve a leer el archivo de configuración * |

Los que llevan * solo los puede usar quien tiene el nivel máximo.

## Configuración

`config/celine-backup.json`. Lo que se cambia con los comandos o en la web se guarda aquí:

    {
      "intervalMinutes": 60,
      "onlyIfPlayed": true,
      "keep": 10,
      "maxDays": 0,
      "maxGB": 0,
      "folder": "backups",
      "compression": 1,
      "startAgain": true,
      "dimensions": {"minecraft:overworld": true, "minecraft:the_end": true, "minecraft:the_nether": true}
    }

- `intervalMinutes`: 0, o entre 5 y 43200 (30 días).
- `folder`: desde la carpeta del servidor, o una ruta entera como `E:/copias`. Mejor en otro disco. Solo se cambia aquí.
- `compression`: de 0 a 9. El mapa ya está comprimido, así que más de 1 tarda mucho y ahorra poco.
- `startAgain`: si el mod enciende el servidor después de volver a una copia. Solo en Windows. Ponlo en `false` si
  ya tienes algo que lo enciende cuando se cierra. Un `.bat` que se repite solo se reconoce, y no hace falta.
- Los jugadores y los datos del mundo se copian siempre. Una dimensión que no está en la lista también se copia.

Si el archivo tiene un error, el mod no lo toca ni hace copias solo hasta que se arregle.

## Cómo copia

Cada copia es un zip con el mundo entero, no solo lo que ha cambiado: ocupa casi lo mismo que el mundo. Antes
comprueba que quepa. Mientras copia, el juego no escribe el mapa (como con `/save-off`), y un archivo que cambie
mientras se lee se vuelve a leer. Una copia a medias no se queda en la carpeta.

Los límites solo borran copias automáticas y nunca la última. **Las que haces a mano se quedan** hasta que las borres.

## Cómo vuelve

1. Prepara la copia con el servidor en marcha y comprueba cada archivo. Hace falta sitio para otro mundo.
2. Avisa a los jugadores y 30 segundos después cierra el servidor. Hasta entonces, `/backup cancel`.
3. Lo enciende otra vez y, antes de abrir el mundo, pone el de la copia en su lugar.

Hacer una copia nunca para el servidor; volver a una sí, porque el juego tiene el mundo abierto. En Windows lo enciende
el mod: si lo abriste con un `.bat`, vuelve a abrir ese mismo `.bat` en una ventana nueva y cierra la vieja. En Linux
tiene que hacerlo tu alojamiento, o tú. El mundo que había queda al lado, como
`world-before-<fecha>`, y no se borra solo. Una dimensión que no estaba en la copia se queda como está ahora.

## Compilar y probar

    sh build.sh <carpeta de un servidor Fabric ya arrancado una vez> <carpeta bin de un JDK 25>
    node test/server.mjs <carpeta del servidor de pruebas> <java> out/celine-backup-0.1.0.jar

Lo segundo borra el mundo de esa carpeta. No lo uses con tu servidor.
