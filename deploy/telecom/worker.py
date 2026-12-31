from encoder import Encoder
import rpc

encoder = Encoder()


def embeddings(data):
    pages = data["pages"]
    if not isinstance(pages, list) or not 1 <= len(pages) <= 20:
        raise ValueError()
    for page in pages:
        if not isinstance(page, list) or not 1 <= len(page) <= 16 or not all(
                isinstance(x, str) and 0 < len(x) <= 1500 for x in page):
            raise ValueError()
    return {"model": encoder.version, "vectors": [encoder.encode(page) for page in pages]}


if __name__ == "__main__":
    rpc.serve("/run/secrets/lab.telecom.key", {"/v1/encode": embeddings})
