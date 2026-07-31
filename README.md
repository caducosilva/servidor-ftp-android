<div align="center">

# Servidor FTP

**Servidor FTP/FTPS nativo para Android.** Acesse todos os arquivos do celular a partir
de qualquer computador da rede, sem nuvem, sem cabo, sem conta em lugar nenhum.

[![Licença: MIT](https://img.shields.io/badge/licen%C3%A7a-MIT-blue.svg)](LICENSE)
[![Android 7+](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-3DDC84.svg)](#instalar)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF.svg)](https://kotlinlang.org)
[![APK 1,4 MB](https://img.shields.io/badge/APK-1%2C4%20MB-lightgrey.svg)](#instalar)
[![Sem dependências de FTP](https://img.shields.io/badge/protocolo-escrito%20do%20zero-orange.svg)](#o-protocolo-foi-escrito-do-zero)

[English](README.en.md) · [Instalar](#instalar) · [Segurança](#segurança) · [Testes](#testes) · [Decisões técnicas](#decisões-técnicas)

</div>

<div align="center">
<img src="docs/tela-principal.png" width="270" alt="Tela principal com o endereço do servidor"/>
<img src="docs/tela-configuracoes.png" width="270" alt="Configurações"/>
<img src="docs/tela-registro.png" width="270" alt="Registro de comandos FTP em tempo real"/>
</div>

---

## Por que existe

Os servidores FTP de Android que estão nas lojas fazem o básico, mas tropeçam
justo onde dói: caem no meio de uma transferência grande, engasgam com nome de
arquivo acentuado, mandam a senha em texto puro sem oferecer alternativa, e
morrem em segundo plano nas versões novas do Android, que apertaram bastante as
regras de serviço em primeiro plano.

Este aqui resolve esses quatro pontos e implementa o protocolo por conta
própria, sem biblioteca de FTP de terceiros.

## Recursos

- **Acesso total ao armazenamento**: listar, navegar, baixar, enviar, renomear,
  mover, criar pasta e apagar. Inclusive apagar pasta cheia, que o FTP puro não
  prevê e a maioria dos servidores recusa.
- **FTPS explícito (`AUTH TLS`)** com TLS 1.3, protegendo canal de controle e de
  dados. Certificado autoassinado gerado uma vez e fixo, com a impressão digital
  SHA-256 exibida na tela para você conferir no cliente.
- **Não cai.** Serviço em primeiro plano do tipo `specialUse`, o único sem teto
  de duração no Android 15+, mais *wake lock* de CPU e Wi-Fi. Sobrevive à tela
  apagada e a você tirar o app dos recentes.
- **Retomar transferência** (`REST`), modo passivo e ativo, IPv4 e faixa de
  portas passivas configurável.
- **UTF-8 de verdade**: acento, espaço, cedilha, japonês e emoji em nome de
  arquivo, sem corromper nada.
- **Escuta em todas as interfaces**: Wi-Fi, ponto de acesso, USB tethering, VPN
  e dados móveis, com o endereço de cada uma listado e rotulado na tela.
- **Registro ao vivo** de cada comando e resposta, útil para depurar cliente
  esquisito. A senha nunca aparece nele.
- Um APK universal de 1,4 MB, sem código nativo, de Android 7 a 16.

## Instalar

Baixe o APK em [**Releases**](../../releases) e abra no celular. O Android vai
pedir para liberar "instalar apps desconhecidos" para o seu gerenciador de
arquivos, é o normal para app fora da Play Store.

Pelo cabo:

```bash
adb install -r servidor-ftp-1.0.apk
```

### Primeiro uso

1. Toque em **Conceder** no aviso vermelho. Isso abre a tela "Acesso a todos os
   arquivos" do Android. Sem essa permissão o servidor só enxerga a pasta
   privada do app.
2. Toque em **Gerar nova** para criar sua senha.
3. Toque em **Ignorar otimização de bateria**. Sem isso, fabricantes como
   Samsung e Xiaomi matam o serviço depois de algumas horas.
4. **Iniciar servidor**. Toque no endereço para copiá-lo.

Agora é só usar endereço, usuário e senha em qualquer cliente: FileZilla,
WinSCP, Cyberduck, Solid Explorer, `lftp`, ou digitando `ftp://192.168.0.15:2121`
direto na barra do explorador de arquivos do Windows ou do Linux.

## Configurações

| Opção | Para que serve |
|---|---|
| **Porta** | 2121 por padrão. Abaixo de 1024 exige root, e o app recusa com uma mensagem clara em vez de falhar em silêncio. |
| **Pasta raiz** | O que o cliente enxerga como `/`. Padrão `/storage/emulated/0`. Pode apontar para o cartão SD, ou para `/storage` para ver todos os volumes de uma vez. |
| **Aceitar FTPS** | Ligado por padrão. Quando o cliente pede `AUTH TLS`, senha e arquivos passam criptografados. |
| **Exigir FTPS** | Recusa qualquer login sem criptografia. Ligue ao usar fora da sua rede. |
| **Somente leitura** | Bloqueia enviar, apagar, mover e renomear. |
| **Acesso anônimo** | Entra sem senha. Só em rede de confiança. |
| **Somente Wi-Fi** | Desligado, o servidor também responde pela interface de dados móveis. |
| **Manter Wi-Fi e CPU ativos** | Segura os *wake locks*. Sem isso, transferência longa com a tela apagada fica lenta ou cai. |
| **Iniciar junto com o celular** | Sobe o servidor depois de reiniciar. |
| **Faixa de portas passivas** | 50000,50100. Só mexa para liberar portas específicas num firewall. |
| **IP externo a anunciar** | Preencha se o celular estiver atrás de NAT com a porta redirecionada. |

## Segurança

FTP nasceu em 1971, quando ninguém imaginava Wi-Fi de aeroporto. Levar isso a
sério exigiu algum cuidado:

- **A senha é aleatória desde a primeira execução.** A instalação nunca nasce
  aberta esperando você lembrar de fechá-la.
- **Comparação de senha em tempo constante**: e 1,5 s de atraso a cada tentativa
  errada. Isso derruba a taxa de tentativa em massa a um patamar em que atacar
  não compensa.
- **Prisão de diretório testada.** Todo caminho é canonicalizado antes de
  qualquer acesso, `../../../..` para na raiz e link simbólico apontando para
  fora é recusado. Tem teste automatizado para os dois casos.
- **A senha nunca vai para o registro.** O comando `PASS` aparece como
  `PASS ***` (visível na terceira captura de tela).
- **A identidade TLS é estável.** O certificado é gerado uma vez e guardado num
  PKCS#12 no armazenamento privado do app, então a impressão digital não muda a
  cada reinício, é ela que faz o papel de autoridade certificadora aqui.

**FTP sem TLS manda a senha legível na rede.** Na sua rede doméstica isso é um
risco aceitável. Em Wi-Fi de café, hotel ou aeroporto, ligue **Exigir FTPS**.

## Sobre acessar pelos dados móveis

O servidor **escuta em todas as interfaces**, dados móveis inclusive. Isso foi
verificado no aparelho: com o Wi-Fi desligado, o socket segue em `*:2121` e o
celular fica com IP em `rmnet_data0`.

O limite não está no app, está na operadora. O IP que ela entrega é algo como
`10.37.89.46`, endereço privado dentro do CGNAT dela. Ninguém na internet
consegue abrir conexão para esse IP, porque ele não existe fora da rede da
operadora. **Nenhum app de FTP contorna isso**, e desconfie de qualquer um que
prometa o contrário.

O que funciona de verdade:

1. **VPN entre os seus aparelhos**, Tailscale, ZeroTier ou WireGuard. Cada
   dispositivo ganha um IP privado e fixo que funciona de qualquer lugar do
   mundo. O servidor passa a responder nele automaticamente, e o endereço
   aparece na lista rotulado como "VPN". É também muito mais seguro do que
   deixar um FTP exposto na internet aberta. É o caminho recomendado.
2. **Ponto de acesso do próprio celular**, quem conectar nele enxerga o
   servidor direto.
3. **IP público**, se a sua operadora fornecer: preencha o campo "IP externo" e
   redirecione a porta.

## Testes

Suíte de 35 verificações rodando contra o aparelho de verdade, não emulador.
Executada num **Galaxy S25 Ultra (SM-S938B, Android 16 / SDK 36)**:

```bash
python3 teste/teste_ftp.py 192.168.0.15 2121 android SUA_SENHA
```

| Verificação | Resultado |
|---|---|
| Upload / download de 3 MB, SHA-256 conferido | 16,7 / 14,4 MB/s |
| Mesma coisa com a tela apagada | 8,3 / 10,3 MB/s, íntegro |
| App em segundo plano e removido dos recentes | serviço sobrevive |
| FTPS explícito, incluindo `PROT P` no canal de dados | TLS 1.3 |
| `REST`, retomar download interrompido | byte a byte correto |
| Nome com acento, espaço, japonês e emoji | preservado |
| Fuga da raiz via `../../..` e via `SIZE` fora da árvore | bloqueado |
| Modo ativo (`PORT`) e 4 clientes simultâneos | ok |
| Apagar pasta cheia | ok, recursivo |
| Senha errada | recusada |

**35 de 35 passando.**

## Decisões técnicas

Três escolhas que valem explicação, porque não são as óbvias.

### O protocolo foi escrito do zero

Nenhuma biblioteca de FTP. Apache FTPServer traria o MINA junto e vários
megabytes num app que inteiro tem 1,4 MB, além de assumir um sistema de arquivos
que não é o do Android. `FtpSession.kt` implementa RFC 959 mais as extensões que
os clientes atuais realmente usam: 3659 (`MLSD`/`SIZE`/`MDTM`/`REST`), 2428
(`EPSV`/`EPRT`), 2640 (UTF-8) e 4217 (FTPS).

### Certificado X.509 montado em DER puro

O Android não expõe API pública para emitir certificado autoassinado, e a saída
padrão seria o BouncyCastle, vários megabytes para gerar um único certificado.
`SelfSignedCert.kt` escreve o ASN.1 na mão: ~150 linhas contra uma dependência
inteira. Vale a leitura se você nunca viu de perto como um certificado é
construído byte a byte.

### `specialUse` em vez de `dataSync`

O Android 15 passou a limitar serviços `dataSync` a 6 horas por dia. Um servidor
FTP precisa ficar de pé por tempo indeterminado, então o tipo correto é
`specialUse`, que não tem teto. É a diferença entre o servidor sobreviver à
noite ou não.

### O bug que só aparece com TLS ligado

Vale registrar porque é o tipo de coisa que teste automatizado pega e revisão de
código não. A primeira versão fazia o *handshake* TLS do canal de dados **antes**
de responder `150` ao cliente. Só que o cliente espera o `150` para então mandar
o `ClientHello`. Os dois lados ficavam parados esperando um pelo outro, até o
tempo esgotar.

Em FTP simples nada disso aparecia, todos os testes passavam. A correção foi
separar `openDataConnection()` (aceita o socket) de `secureData()` (envolve em
TLS), com o `150` entre os dois.

## Compilar

Precisa de JDK 17 e do Android SDK (plataforma 35). O Gradle vem pelo wrapper.

```bash
git clone https://github.com/caducosilva/servidor-ftp-android.git
cd servidor-ftp-android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew assembleDebug
```

Para gerar uma release assinada, crie sua própria chave e um
`app/keystore.properties` apontando para ela:

```bash
keytool -genkeypair -v -keystore app/minha-chave.jks -alias release \
  -keyalg RSA -keysize 4096 -validity 10950 -storetype PKCS12

cat > app/keystore.properties <<'EOF'
storeFile=app/minha-chave.jks
storePassword=SUA_SENHA
keyAlias=release
keyPassword=SUA_SENHA
EOF

./gradlew assembleRelease
```

O `.gitignore` já bloqueia `*.jks` e `keystore.properties`, chave de assinatura
não vai para repositório nenhum, nunca.

## Estrutura

```
app/src/main/java/com/caduco/ftpserver/
├── MainActivity.kt        tela única: estado, credenciais, configurações, registro
├── FtpService.kt          serviço em primeiro plano, wake locks, notificação
├── BootReceiver.kt        religa depois de reiniciar o celular
├── ServerBus.kt           estado compartilhado entre serviço e tela
├── Prefs.kt               configuração persistida
├── NetUtils.kt            descoberta e classificação das interfaces de rede
├── ftp/
│   ├── FtpServer.kt       laço de accept, limite de clientes
│   ├── FtpSession.kt      o protocolo em si, uma thread por cliente
│   ├── FtpFs.kt           caminhos virtuais presos à raiz
│   └── Listing.kt         formatação de LIST/MLSD e de datas
└── tls/
    ├── TlsProvider.kt     identidade TLS persistida em PKCS#12
    └── SelfSignedCert.kt  certificado X.509 autoassinado escrito em DER puro
```

## Licença

[MIT](LICENSE), use, modifique e redistribua à vontade, inclusive
comercialmente. Só mantenha o aviso de copyright.

## Autor

**Carlos Eduardo**
[GitHub @caducosilva](https://github.com/caducosilva) · [Instagram @caducosilva](https://www.instagram.com/caducosilva/)

Se este projeto te foi útil, deixar uma estrela ajuda outras pessoas a encontrá-lo.

## Contato

Autor: Carlos Eduardo

- LinkedIn: https://www.linkedin.com/in/carlos-da-silva20ba5740a
- Instagram: https://www.instagram.com/caducosilva
- GitHub: https://github.com/caducosilva
