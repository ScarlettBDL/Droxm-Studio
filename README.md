# Droxm Studio
Editor de video para Android (Kotlin + Compose + Media3). Android 10 o superior.

## Compilar
Subí la carpeta a un repo de GitHub (con `.github/`). En **Actions → Build APK** se descarga el APK.

## Incluye
- Videos y fotos en línea de tiempo: dividir, recortar, reordenar, duplicar, borrar, deshacer
- Capas de texto, imagen, formas y audio; mover, escalar y rotar con los dedos
- Formatos 9:16, 16:9, 1:1 y 4:5; autoguardado; exporta MP4 a Movies/DroxmStudio
- Keyframes con curvas, animaciones de entrada y salida, efectos, máscaras y fuentes
- Subtítulos automáticos sin conexión (Vosk) con 8 plantillas animadas
- Dibujo con lápiz o por puntos, selección múltiple, unir capas y curvas propias
- Velocidad, volumen, filtros, ajustes de color y transiciones; extraer audio; 720p o 1080p
- 19 efectos de video en capas, transiciones, fondos, sonidos, grabación de voz, capas con bloqueo e imán
- Efectos apilables por capa con keyframes (desenfoques, brillo, Motion Tile, distorsiones, eco, repetidor, barrido, exprimir para hablar...), mezcla y máscara
- Fondos animados generados (malla, partículas, grilla en perspectiva, rayos, cuadrículas...)
- Cámara libre: mueve, acerca, gira e inclina toda la escena con keyframes; las capas tienen distancia (parallax)
- Dirección fija para el conector con ngrok (cuenta gratis) o un túnel con nombre de Cloudflare
- Revisión por MCP: avisos de textos cortados, niveles de audio, cuadros clave y papel cebolla
- Video sobre video (con croma), invertir clip, reducir ruido, detectar el ritmo, exportar GIF y 4K
- 3D configurable: inclinar capas y video, volumen (extrusión) con color de canto, movimientos (girar, voltereta, vaivén, flotar), 6 efectos 3D de video y entradas y salidas en 3D; todo también por MCP
- Herramientas MCP: galería, música y ritmo, keyframes, lotes, tira de cuadros, subtítulos, voz en off, cortar silencios, rampas de velocidad, fuentes, estilos y más. No incluye quitar fondos sin croma ni modos de fusión
- Túnel integrado (cloudflared) para agregar la app como conector en Claude; la dirección cambia en cada apertura
- MCP: una IA puede editar el proyecto (dock → IA). Apagado por defecto, con clave; por Wi-Fi es opcional y sin cifrar

## Pendiente
Modos de fusión con el video, croma, video sobre video, invertir clip, curvas de velocidad y desenfoques.
