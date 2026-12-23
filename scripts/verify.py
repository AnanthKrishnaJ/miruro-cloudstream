"""Check CloudStream's Android installation chain, locally or anonymously on GitHub."""
from argparse import ArgumentParser
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
from urllib.request import urlopen
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
repo = "AnanthKrishnaJ/miruro-cloudstream"
base = f"https://raw.githubusercontent.com/{repo}"
parser = ArgumentParser(description=__doc__)
parser.add_argument("--published", action="store_true", help="read the three public GitHub files")
args = parser.parse_args()


def fetch(url, local_file):
    if not args.published:
        return (root / local_file).read_bytes()
    with urlopen(url, timeout=30) as response:
        data = response.read()
        print(response.status, url, len(data), "bytes")
        return data


def check(ok, message):
    if not ok:
        raise SystemExit(message)


manifest = json.loads(fetch(f"{base}/main/repo.json", "repo.json"))
check(manifest["manifestVersion"] == 1, "Wrong repository version")
index_url = f"{base}/builds/plugins.json"
check(manifest["pluginLists"] == [index_url], "Repository points at an unexpected index")
plugin, = json.loads(fetch(index_url, "build/plugins.json"))
check(plugin["apiVersion"] == 1 and plugin["status"] == 1, "Unexpected plugin status or API")
check(plugin["name"] == plugin["internalName"] == "Miruro", "Invalid extension name")
check(plugin["url"] == f"{base}/builds/Miruro.cs3", "Unexpected plugin URL")
package = fetch(plugin["url"], "Miruro/build/Miruro.cs3")
check(len(package) == plugin["fileSize"], "Incorrect file size")
digest = sha256(package).hexdigest()
check(plugin["fileHash"] == "sha256-" + digest, "Package digest differs from index")
with ZipFile(BytesIO(package)) as archive:
    check(archive.testzip() is None, "Damaged ZIP archive")
    meta = json.loads(archive.read("manifest.json"))
    check(meta["version"] == plugin["version"], "Manifest and index versions differ")
    check(meta["name"] == plugin["internalName"], "Manifest and index names differ")
    check(meta["pluginClassName"] == "dev.ananth.miruro.MiruroPlugin", "Wrong plugin class")
    dex = archive.read("classes.dex")
    signature = b"L" + meta["pluginClassName"].replace(".", "/").encode() + b";"
    check(dex.startswith(b"dex\n") and signature in dex, "Android entry point missing")
    check(b"Ldev/ananth/miruro/MiruroProvider;" in dex, "Missing Miruro provider")
print("Verified Miruro version", meta["version"], "SHA-256", digest)
