cd /Volumes/Development/NetBeansProjects/libheif-org-1.23.7

# Prüfen, ob die Presets-Datei überhaupt da ist
ls CMakePresets.json

# Reste des fehlgeschlagenen Versuchs entfernen
rm -rf build

cmake -S . -B build --preset=release \
  -DWITH_X264=ON -DWITH_X264_PLUGIN=ON \
  -DWITH_OPENJPH_ENCODER_PLUGIN=ON \
  -DCMAKE_INSTALL_PREFIX="$HOME/libheif-dist" \
  -DPLUGIN_DIRECTORY="$HOME/libheif-dist/lib/libheif/plugins"

cmake --build build -j$(sysctl -n hw.ncpu)
cmake --install build