# servidor-ftp-android

Aplicativo Android leve para transformar o celular em um servidor FTP e transferir arquivos via Wi-Fi sem cabos.

---

## O problema

1. **O que é:** O **servidor-ftp-android** é um aplicativo Android nativo desenvolvido em Kotlin.
2. **Qual necessidade ataca:** Permite transferir arquivos entre o computador e o celular sem necessidade de cabo USB.
3. **Por que existe:** Conectar cabos USB ou usar nuvem para enviar arquivos grandes dentro de casa é demorado.
4. **Qual o objetivo:** Criar um ponto de acesso FTP local de 1 clique para acessar o armazenamento do celular pelo Windows Explorer.

---

## Recursos

- ✅ **Transferência sem Fios:** Acesse todas as pastas do celular na rede Wi-Fi local.
- ✅ **Sem Limite de Velocidade:** Transfere dados na velocidade máxima do seu roteador Wi-Fi.
- ✅ **Conexão Segura:** Permite definir usuário e senha de acesso ao FTP.

---

## Instalação

### Pré-requisitos
- Android 8.0 ou superior

### Compilação
```bash
git clone https://github.com/caducosilva/servidor-ftp-android.git
cd servidor-ftp-android
./gradlew assembleRelease
```

---

## Como usar

1. Abra o app no celular conectado ao Wi-Fi.
2. Toque no botão **Iniciar Servidor**.
3. No computador, abra o Explorador de Arquivos e digite o endereço exibido na tela (ex: `ftp://192.168.1.15:2121`).

---

## Configuração

| Campo | Padrão |
|---|---|
| `Porta FTP` | `2121` |

---

## Detalhes técnicos relevantes

- **Engine:** Servidor FTP leve integrado em Kotlin.

---

## Testes

```bash
./gradlew test
```

---

## Problemas comuns

| Mensagem de erro | Causa provável | Solução |
|---|---|---|
| `Connection timed out` | O celular e o PC estão em redes Wi-Fi diferentes | Garanta que ambos os dispositivos estejam conectados na mesma rede local |

---

## Apoie o projeto

Se este projeto te ajudou, considere fazer uma doação via PIX:

```
f74458dc-2a36-49bd-9250-1cef4365ebb8
```

---

## Licença

[MIT](LICENSE) — Carlos Eduardo
