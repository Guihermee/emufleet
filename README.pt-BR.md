<div align="center">

# 📱📱📱 EmuFleet

**Gerencie uma frota de emuladores Android em um único app desktop.**

[English 🇺🇸](README.md)

</div>

---

## O que é

O EmuFleet é um painel de controle open source em **Kotlin + Compose Desktop** para o
**Android Emulator oficial** do Android SDK. A ideia é a mesma do multi-instância do BlueStacks,
só que sem Android modificado, sem anúncios e com código aberto.

## Funcionalidades

- **Player embutido**: cada instância abre dentro do EmuFleet, com barra lateral estilo BlueStacks
  (voltar, home, recentes, volume, power, print, instalar APK, abrir app). Mouse = toque,
  `Ctrl` + roda do mouse = pinch (zoom com dois dedos), teclado = teclado, `Esc` = voltar. Jogos em paisagem giram sozinhos.
- **Macros**: grave toques, arrastos, pinch, digitação e botões, e repita 1×, 5×, 10× ou para sempre,
  com pausa entre repetições e velocidade de 0,5× a 4×
- **Controles de jogo (mapeamento de teclado)**: teclas viram toques na tela e WASD/setas viram
  um joystick virtual. Você arrasta os controles por cima do jogo num editor visual, e cada app
  tem o seu perfil, carregado sozinho quando o app abre.
- **Macro em todas as instâncias** ao mesmo tempo, ajustada à resolução de cada uma
- **Clonar instâncias** a partir de um dispositivo virtual existente
- **Qualquer versão do Android**: escolha a versão de cada instância nova entre as imagens
  instaladas no SDK (baixe mais no Android Studio → SDK Manager)
- **Celular ou tablet**: escolha a tela de cada instância (celular, celular grande, tablet pequeno,
  tablet em paisagem ou tamanho e DPI personalizados)
- **Iniciar / parar todas**, com intervalo configurável entre uma e outra
- **Instalar um APK em todas** as instâncias rodando, em paralelo
- **Abrir um app em todas** as instâncias ao mesmo tempo
- Ajuste de **RAM, núcleos de CPU e armazenamento** por instância (instâncias novas já vêm com 16 GB)
- **Cold boot** e **wipe** (resetar para o estado de fábrica)
- **Log de atividades** ao vivo e logs brutos de cada emulador

## Requisitos

- Windows 10/11 e JDK 21
- Android SDK com **Android Emulator** e **Platform-Tools** (vêm com o Android Studio)
- Pelo menos **um dispositivo virtual** criado no *Device Manager* do Android Studio.
  Recomendo uma imagem `x86_64` com Google Play, Android 11 ou superior, que roda a maioria dos jogos só-ARM.
- Virtualização ativa na BIOS e **Plataforma do Hipervisor do Windows** ligada

## Instalação

1. Baixe o `EmuFleet-<versão>.msi` (ou `.exe`) na página de [Releases](https://github.com/Guihermee/emufleet/releases).
2. Execute. Ele instala só para o seu usuário (sem precisar de administrador) e cria atalhos no
   menu Iniciar e na área de trabalho.
3. Para atualizar, rode o instalador da versão nova: ele substitui a antiga e mantém suas macros,
   controles de jogo e configurações (ficam em `%APPDATA%\EmuFleet`).

O instalador já traz o Java embutido. Você só precisa do Android SDK e de um dispositivo virtual.

## Como rodar (a partir do código)

```bash
./gradlew run
```

Ou abra a pasta no IntelliJ IDEA / Android Studio e rode o `Main.kt`.

Para gerar os instaladores: `./gradlew packageMsi packageExe` (saem em `app/build/compose/binaries/main/`).
A versão fica num lugar só: `emufleet.version` no [`gradle.properties`](gradle.properties).

### Como usar

1. Clique em **Start** numa instância. Quando aparecer *Running*, clique em **Open**.
2. Use o mouse como dedo. Segure `Ctrl` e gire a roda do mouse para dar zoom com dois dedos (pinch).
   Use o teclado para digitar. `Esc` é o botão voltar do Android.
3. Para criar uma macro: **Record new macro** (ou ⏺ na barra lateral), jogue normalmente,
   clique em **Stop recording** e dê um nome.
4. Escolha quantas vezes repetir (∞ = até parar), a pausa e a velocidade, e clique em ▶.
   Em **⋮ → Play on all running** a macro roda em todas as instâncias de uma vez.
5. Para jogar com o teclado, abra o jogo e clique em 🎮 na barra lateral (ou em **Set up game
   controls**). Adicione um **Tap**, arraste até o botão do jogo e aperte a tecla desejada.
   Adicione um **Joystick** e arraste até o analógico do jogo (WASD, setas ou IJKL; gire a roda
   do mouse em cima dele para mudar o tamanho). Clique em **Save**. O chip no topo liga e desliga
   os controles, para você conseguir digitar no chat.

## Como funciona

Cada instância é um AVD. O EmuFleet lê e escreve os arquivos do AVD direto em `~/.android/avd`.
Cada emulador recebe sua própria porta (5554, 5556…) e sobe sem janela, com a API gRPC ligada:
o EmuFleet recebe a tela por ela e manda os toques de volta. A cada 2 segundos o app consulta o `adb`
para saber o que está rodando. Detalhes em [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Licença

MIT. O EmuFleet **não inclui nem redistribui** o Android SDK, o emulador ou as imagens de sistema:
você instala tudo isso pelo Android Studio, nos termos do Google. Android é marca registrada da
Google LLC, e este projeto não tem vínculo com o Google.
