# Android APK (teste)

O APK de teste é publicado como artefato do GitHub Actions para evitar colocar um binário gerado diretamente no histórico do Git.

## Baixar

1. Abra o [workflow Android — build 45](https://github.com/arthurzrrr/ss-link/actions/runs/53196447751).
2. Na seção **Artifacts**, baixe **ss-link-android-debug**.
3. Extraia o ZIP e instale o arquivo `app-debug.apk` em um aparelho Android ARM64.

Este APK foi compilado no commit `960837c0bbaa32131da1aee36b4f953945b5450a`. O artefato do Actions expira em 7 dias; gere uma nova compilação para obter outro APK após esse prazo.

## Estado deste build

Build de depuração. Inclui o core Azahar ARM64 no pacote, mas a execução real do jogo, a leitura da memória de Pokémon X/Y e a sincronização entre dois aparelhos ainda precisam ser verificadas em dispositivos físicos. Não é ainda uma versão multiplayer pronta para jogar.
