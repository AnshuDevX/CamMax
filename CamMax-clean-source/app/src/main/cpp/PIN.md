# Xiph RNNoise

Source https://github.com/xiph/rnnoise/tree/1cbdbcf1283499bbb2230a6b0f126eb9b236defd

Downloaded GitHub ZIP SHA-256 27edefa67b7e3b15019494bd11626194022dc8333024fdf1c724e4f455411046.
The C sources and headers under rnnoise are the inference subset from this revision. The built-in Keras-generated rnn_data.c comes from the same tree under its repository BSD terms. It carries no separate model license or external weights dependency. COPYING and per-file terms are retained and included in assets/licenses/RNNoise.txt. The external model reader, training tools and newer separately distributed model archives are excluded.

The reference example uses 48 kHz mono, 480 signed-16-scale floats per call and discards one priming frame. CamMax delays the filtered dry path by the same frame, mixes linearly and emits the original timestamp. The optional wind filter is additional to RNNoise's internal high-pass. Limiting is applied after user gain. All-zero tail padding is trimmed to the actual input duration.
