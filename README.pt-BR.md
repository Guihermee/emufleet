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

- **Clonar instâncias** a partir de um dispositivo virtual existente
- **Iniciar / parar todas**, com intervalo configurável entre uma e outra
- **Instalar um APK em todas** as instâncias rodando, em paralelo
- **Abrir um app em todas** as instâncias ao mesmo tempo
- **Modo headless** + abrir a tela de qualquer instância com o [scrcpy](https://github.com/Genymobile/scrcpy)
- Ajuste de **RAM e núcleos de CPU** por instância
- **Cold boot** e **wipe** (resetar para o estado de fábrica)
- **Log de atividades** ao vivo e logs brutos de cada emulador

## Requisitos

- Windows 10/11 e JDK 21
- Android SDK com **Android Emulator** e **Platform-Tools** (vêm com o Android Studio)
- Pelo menos **um dispositivo virtual** criado no *Device Manager* do Android Studio.
  Recomendo uma imagem `x86_64` com Google Play, Android 11 ou superior, que roda a maioria dos jogos só-ARM.
- Virtualização ativa na BIOS e **Plataforma do Hipervisor do Windows** ligada
- *(Opcional)* scrcpy no `PATH`

## Como rodar

```bash
./gradlew run
```

Para gerar um instalador: `./gradlew packageMsi`.

## Como funciona

Cada instância é um AVD. O EmuFleet lê e escreve os arquivos do AVD direto em `~/.android/avd`.
Cada emulador recebe sua própria porta (5554, 5556…). A cada 2 segundos o app consulta o `adb`
para saber o que está rodando. Detalhes em [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Licença

MIT. O EmuFleet **não inclui nem redistribui** o Android SDK, o emulador ou as imagens de sistema:
você instala tudo isso pelo Android Studio, nos termos do Google. Android é marca registrada da
Google LLC, e este projeto não tem vínculo com o Google.
