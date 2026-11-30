"""End-to-end check that a composed per-service command selects the right byedpi group by SNI.
Usage: python3 groups_e2e.py "<command>" "<dict sni->expected group>"
"""
import os, socket, ssl, subprocess, time, shlex, threading, re, sys
def client_hello(sni):
    ctx = ssl.create_default_context(); inc, out = ssl.MemoryBIO(), ssl.MemoryBIO()
    obj = ctx.wrap_bio(inc, out, server_hostname=sni)
    try: obj.do_handshake()
    except ssl.SSLWantReadError: pass
    return out.read()
s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(('0.0.0.0', 4446)); s.listen(50)
def loop():
    while True:
        c, _ = s.accept()
        def h(c):
            try:
                c.settimeout(2); c.recv(65536); time.sleep(1.5)
            except Exception: pass
            c.close()
        threading.Thread(target=h, args=(c,), daemon=True).start()
threading.Thread(target=loop, daemon=True).start()
def via(pport, ip, data):
    c = socket.create_connection(('127.0.0.1', pport), timeout=3)
    c.sendall(b'\x05\x01\x00'); c.recv(2)
    c.sendall(b'\x05\x01\x00\x01' + socket.inet_aton(ip) + (4446).to_bytes(2, 'big')); c.recv(10)
    c.sendall(data); time.sleep(0.2); c.close()
cmd = sys.argv[1]
p = subprocess.Popen([os.environ.get('CIADPI', 'app/src/main/cpp/byedpi/ciadpi'), '-i', '127.0.0.1', '-p', '11093', '-x1'] + shlex.split(cmd), stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
time.sleep(0.7)
expect = eval(sys.argv[2])
for n, sni in enumerate(expect):
    via(11093, '127.0.1.%d' % (n + 2), client_hello(sni)); time.sleep(0.1)
time.sleep(0.3); p.terminate(); log = p.communicate()[0].decode()
got = {}
cur = None
for line in log.splitlines():
    m = re.match(r'desync TCP: group=(\d+)', line)
    if m: cur = int(m.group(1)); continue
    m = re.match(r'host: (\S+)', line)
    if m and cur is not None:
        got.setdefault(m.group(1), cur); cur = None
ok = 0
for sni, exp in expect.items():
    r = 'PASS' if got.get(sni) == exp else 'FAIL'; ok += r == 'PASS'
    print(r, sni, 'expected', exp, 'got', got.get(sni))
print('total', ok, '/', len(expect))
sys.exit(0 if ok == len(expect) else 1)
