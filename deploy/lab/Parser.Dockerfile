ARG BASE=python:3.13-slim
FROM ${BASE}
WORKDIR /srv
RUN apt-get update && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-chi-sim tesseract-ocr-eng && rm -rf /var/lib/apt/lists/*
ENV RERAG_OCR_ENABLED=true
ARG PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/
COPY requirements.txt .
RUN pip install --no-cache-dir --require-hashes -r requirements.txt
COPY app app
USER 10001
ENTRYPOINT ["sh", "-ec", "export RERAG_PARSER_TOKEN=$(cat /run/secrets/lab.parser.token); exec python -B -m uvicorn app.main:app --host 0.0.0.0 --port 8081"]
