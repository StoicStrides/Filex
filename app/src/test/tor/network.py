"""Runs a private Tor network on this computer, for TorTest. Nothing in it reaches the internet.

    python3 network.py /tmp/tornet        starts it, and waits until it works
    python3 network.py /tmp/tornet stop
    python3 network.py /tmp/tornet public only starts two clients, on the real network

Needs the "tor" package. Then run the tests with FILEX_TOR_NET=/tmp/tornet.
"""
import os
import pathlib
import re
import shutil
import signal
import subprocess
import sys
import time

home = pathlib.Path(sys.argv[1])
# With few relays, Tor runs out of ways once some of them have looked dead for a while.
AUTHORITIES, RELAYS, CLIENTS = 4, 16, 2


def stop():
    for pid in home.glob("*/pid"):
        try:
            os.kill(int(pid.read_text()), signal.SIGTERM)
        except (OSError, ValueError):
            pass


stop()
if sys.argv[2:] == ["stop"]:
    sys.exit()
time.sleep(1)
shutil.rmtree(home, ignore_errors=True)
public = sys.argv[2:] == ["public"]
if public:
    AUTHORITIES = RELAYS = 0
    home.mkdir(parents=True)

COMMON = "RunAsDaemon 1\n" if public else """TestingTorNetwork 1
PathsNeededToBuildCircuits 0.67
AssumeReachable 1
ShutdownWaitLength 0
SafeLogging 0
RunAsDaemon 1
Address 127.0.0.1
"""
authorities = []
for i in range(AUTHORITIES):
    d = home / f"a{i}"
    (d / "keys").mkdir(parents=True, mode=0o700)
    d.chmod(0o700)
    subprocess.run(
        ["tor-gencert", "--create-identity-key", "--passphrase-fd", "0", "-i", "keys/authority_identity_key", "-s", "keys/authority_signing_key",
         "-c", "keys/authority_certificate", "-m", "12", "-a", f"127.0.0.1:{7000 + i}"], cwd=d, input=b"test\n", check=True, capture_output=True)
    cert = (d / "keys/authority_certificate").read_text()
    v3 = re.search(r"^fingerprint (\w+)", cert, re.M).group(1)
    out = subprocess.run(
        ["tor", "--ignore-missing-torrc", "-f", "/nonexistent", "--quiet", "--list-fingerprint", "--orport", "1", "--dirserver", "x 127.0.0.1:1 " + "f" * 40,
         "--datadirectory", str(d)], capture_output=True, text=True).stdout
    mine = re.search(r"((?:[0-9A-F]{4} ?){10})", out).group(1).replace(" ", "")
    authorities.append(f"DirAuthority a{i} orport={5000 + i} no-v2 v3ident={v3} 127.0.0.1:{7000 + i} {mine}\n")


def run(name, text):
    d = home / name
    d.mkdir(mode=0o700, exist_ok=True)
    (d / "torrc").write_text(COMMON + "".join(authorities) + f"DataDirectory {d}\nPidFile {d}/pid\nLog notice file {d}/log\n" + text)
    subprocess.run(["tor", "--defaults-torrc", "/nonexistent", "--ignore-missing-torrc", "-f", str(d / "torrc"), "--quiet"], check=True)


relay = "SocksPort 0\nExitRelay 0\n"
for i in range(AUTHORITIES):
    run(f"a{i}", relay + f"""Nickname a{i}
OrPort 127.0.0.1:{5000 + i}
DirPort 127.0.0.1:{7000 + i}
AuthoritativeDirectory 1
V3AuthoritativeDirectory 1
ContactInfo a{i}@test.test
V3AuthVotingInterval 20
V3AuthVoteDelay 4
V3AuthDistDelay 4
TestingV3AuthInitialVotingInterval 20
TestingV3AuthInitialVoteDelay 4
TestingV3AuthInitialDistDelay 4
V3AuthNIntervalsValid 2
TestingDirAuthVoteExit *
TestingDirAuthVoteHSDir *
TestingDirAuthVoteGuard *
TestingMinExitFlagThreshold 0
MinUptimeHidServDirectoryV2 0
""")
for i in range(RELAYS):
    run(f"r{i}", relay + f"Nickname r{i}\nOrPort 127.0.0.1:{5100 + i}\n")
# The same settings that Filex uses on a phone, apart from the network that they belong to.
for i in range(CLIENTS):
    run(f"c{i}", f"""SocksPort 127.0.0.1:{9100 + i} OnionTrafficOnly
HTTPTunnelPort 0
ControlPort 127.0.0.1:{9200 + i}
ClientOnly 1
DisableNetwork 1
AvoidDiskWrites 1
ReducedConnectionPadding 1
DormantCanceledByStartup 1
""")

if public:
    sys.exit()
for n in range(120):
    time.sleep(1)
    if all("Bootstrapped 100%" in (home / f"r{i}/log").read_text() for i in range(RELAYS)):
        print(f"ready after {n + 1} seconds")
        break
else:
    sys.exit("the network didn't come up")
