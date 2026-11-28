# Whisper server

A small OpenAI-compatible speech-to-text server (`POST /v1/audio/transcriptions`) for OpenMemo's
**Custom** speech provider. It runs [faster-whisper](https://github.com/SYSTRAN/faster-whisper) on the CPU
with the model kept in memory. The image ships `tiny.en` and `base.en`; pick one with `WHISPER_MODEL`
in `env.homeserver`. Set `WHISPER_API_KEY` there to require a bearer key.

`./deploy-homeserver.sh` builds the image, ships it to the `homeserver` SSH host, binds it to
`127.0.0.1:8792` and publishes it on the tailnet with `tailscale serve` on port 8448 (HTTPS).
In OpenMemo set **Custom** with `https://<host>.<tailnet>.ts.net:8448`.
