# JBL Signature EQ — LG XBOOM CK43N

Equalizador Android com curvas autorais inspiradas em características sonoras associadas a JBL, Sennheiser e Sony.

## Perfis

- **JBL Signature** — grave encorpado, médios equilibrados e agudos suaves.
- **JBL Vocal · Sennheiser** — mais presença vocal sem perder o corpo do grave.
- **JBL Detail · Sony** — mais definição e extensão nos agudos.
- **Neutro** — sem coloração adicional.

As curvas são ajustes próprios aproximados, não presets oficiais ou medições de laboratório. JBL, Sennheiser, Sony e LG são marcas de seus respectivos proprietários. Este projeto não é afiliado, patrocinado ou endossado por essas empresas.

## Compatibilidade

O app tenta utilizar o efeito de equalização global do Android (sessão de áudio 0). O suporte depende da versão do Android e do fabricante; alguns aparelhos bloqueiam esse acesso. O aplicativo informa quando o equalizador global não está disponível e não afirma que modificou o áudio de outros apps nesses casos.

Na LG XBOOM CK43N, mantenha o modo de som em **CLASSIC** e selecione um perfil no app. O efeito global depende também do celular Android conectado por Bluetooth.

## Compilação

O workflow em `.github/workflows/android.yml` compila o APK debug com JDK 17, Android SDK 35 e Gradle 8.9 em cada push na branch `main`. O APK fica disponível como artefato do GitHub Actions e é copiado para `release/app-debug.apk` no repositório.
