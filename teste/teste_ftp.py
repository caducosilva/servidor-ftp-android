#!/usr/bin/env python3
"""Bateria de testes contra o Servidor FTP rodando no celular."""
import ftplib, hashlib, io, os, socket, ssl, sys, time

HOST = sys.argv[1] if len(sys.argv) > 1 else "192.168.0.15"
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 2121
USER = sys.argv[3] if len(sys.argv) > 3 else "android"
PASS = sys.argv[4] if len(sys.argv) > 4 else "TROQUE-AQUI"

ok = fail = 0
def check(name, cond, detail=""):
    global ok, fail
    if cond:
        ok += 1; print(f"  OK   {name}" + (f"  [{detail}]" if detail else ""))
    else:
        fail += 1; print(f"  FALHA {name}  {detail}")

def banner(t): print(f"\n=== {t} ===")

# ---------------------------------------------------------------- FTP simples
banner("1. Conexão e login (FTP simples)")
ftp = ftplib.FTP()
ftp.encoding = "utf-8"
msg = ftp.connect(HOST, PORT, timeout=20)
check("banner 220", msg.startswith("220"), msg.strip())
check("login", ftp.login(USER, PASS).startswith("230"))
feats = ftp.sendcmd("FEAT")
for f in ("UTF8", "MLSD", "SIZE", "MDTM", "REST STREAM", "AUTH TLS", "EPSV"):
    check(f"FEAT anuncia {f}", f in feats)

banner("2. Navegação")
check("PWD é /", ftp.pwd() == "/", ftp.pwd())
raiz = ftp.nlst()
check("LIST da raiz não vazio", len(raiz) > 0, f"{len(raiz)} itens")
print("       " + ", ".join(raiz[:12]))
mlsd = list(ftp.mlsd())
check("MLSD funciona", len(mlsd) > 0, f"{len(mlsd)} entradas")
tem_dcim = any(n == "DCIM" for n, _ in mlsd)
check("enxerga DCIM (acesso total)", tem_dcim)

banner("3. Escrita: mkdir / upload / download")
TESTDIR = "_teste_claude"
try: ftp.rmd(TESTDIR)
except Exception: pass
check("MKD", ftp.mkd(TESTDIR).find(TESTDIR) >= 0)
ftp.cwd(TESTDIR)
check("CWD entrou", ftp.pwd() == f"/{TESTDIR}", ftp.pwd())

dados = os.urandom(3 * 1024 * 1024)          # 3 MB binários
sha_orig = hashlib.sha256(dados).hexdigest()
t0 = time.time()
ftp.storbinary("STOR arquivo.bin", io.BytesIO(dados))
dt = time.time() - t0
check("STOR 3 MB", True, f"{3/dt:.1f} MB/s")
check("SIZE bate", ftp.size("arquivo.bin") == len(dados), str(ftp.size("arquivo.bin")))

buf = io.BytesIO()
t0 = time.time()
ftp.retrbinary("RETR arquivo.bin", buf.write)
dt = time.time() - t0
sha_volta = hashlib.sha256(buf.getvalue()).hexdigest()
check("RETR íntegro (sha256)", sha_orig == sha_volta, f"{3/dt:.1f} MB/s")

banner("4. REST (retomar download interrompido)")
parcial = io.BytesIO()
ftp.retrbinary("RETR arquivo.bin", parcial.write, rest=1024 * 1024)
check("REST devolve o resto", len(parcial.getvalue()) == len(dados) - 1024*1024,
      f"{len(parcial.getvalue())} bytes")
check("conteúdo do resto confere", parcial.getvalue() == dados[1024*1024:])

banner("5. Acentos, espaços e emoji no nome")
nome = "arquivo com acentuação ção 日本 🎉.txt"
ftp.storbinary(f"STOR {nome}", io.BytesIO("olá mundo\n".encode()))
nomes = ftp.nlst()
check("nome UTF-8 preservado", nome in nomes, repr([n for n in nomes if "aceit" in n or "🎉" in n]))
b = io.BytesIO(); ftp.retrbinary(f"RETR {nome}", b.write)
check("conteúdo UTF-8 volta certo", b.getvalue().decode() == "olá mundo\n")

banner("6. Renomear, apagar, subpastas")
ftp.rename("arquivo.bin", "renomeado.bin")
check("RNFR/RNTO", "renomeado.bin" in ftp.nlst())
ftp.mkd("sub/")
ftp.cwd("sub")
ftp.storbinary("STOR dentro.txt", io.BytesIO(b"x" * 100))
ftp.cwd("..")
check("subpasta com arquivo", "sub" in ftp.nlst())
check("MDTM", ftp.sendcmd("MDTM renomeado.bin").startswith("213"))

banner("7. Segurança: escapar da raiz")
try:
    ftp.cwd("../../../../../../")
    escapou = ftp.pwd()
except Exception as e:
    escapou = f"recusado: {e}"
check("../../ não sai da raiz", escapou == "/", str(escapou))
ftp.cwd(f"/{TESTDIR}")
try:
    ftp.size("../../../../etc/hosts"); vazou = True
except Exception:
    vazou = False
check("não lê fora da raiz", not vazou)

banner("8. Senha errada é recusada")
mau = ftplib.FTP(); mau.connect(HOST, PORT, timeout=20)
try:
    mau.login(USER, "senha-errada"); recusou = False
except ftplib.error_perm:
    recusou = True
check("login inválido recusado", recusou)
try: mau.quit()
except Exception: mau.close()

banner("9. FTPS explícito (AUTH TLS)")
ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE
fs = ftplib.FTP_TLS(context=ctx)
fs.encoding = "utf-8"
fs.connect(HOST, PORT, timeout=20)
fs.auth()
check("AUTH TLS aceito", True, fs.sock.version())
fs.login(USER, PASS)
check("login sobre TLS", True)
fs.prot_p()
lst = fs.nlst("/")
check("listagem com PROT P", len(lst) > 0, f"{len(lst)} itens")
b = io.BytesIO()
fs.retrbinary(f"RETR /{TESTDIR}/renomeado.bin", b.write)
check("download 3 MB sobre TLS íntegro", hashlib.sha256(b.getvalue()).hexdigest() == sha_orig)
cert = fs.sock.getpeercert(binary_form=True)
print("       fingerprint SHA-256:", ":".join(f"{x:02X}" for x in hashlib.sha256(cert).digest()))
fs.quit()

banner("10. Vários clientes ao mesmo tempo")
conns = []
for i in range(4):
    c = ftplib.FTP(); c.connect(HOST, PORT, timeout=20); c.login(USER, PASS)
    c.nlst("/"); conns.append(c)
check("4 sessões simultâneas", len(conns) == 4)
for c in conns:
    try: c.quit()
    except Exception: c.close()

banner("11. Modo ativo (PORT) além do passivo")
act = ftplib.FTP(); act.connect(HOST, PORT, timeout=20); act.login(USER, PASS)
act.set_pasv(False)
try:
    n = act.nlst("/"); ativo = len(n) > 0
except Exception as e:
    ativo = False; print("      ", e)
check("PORT/modo ativo funciona", ativo)
try: act.quit()
except Exception: act.close()

banner("12. Limpeza (apagar pasta cheia)")
ftp.cwd("/")
ftp.rmd(TESTDIR)
check("RMD recursivo removeu tudo", TESTDIR not in ftp.nlst())
ftp.quit()

print(f"\n{'='*46}\nRESULTADO: {ok} OK, {fail} falha(s)\n{'='*46}")
sys.exit(1 if fail else 0)
