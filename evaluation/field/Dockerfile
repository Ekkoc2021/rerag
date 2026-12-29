ARG BASE=docker.xuanyuan.run/library/python:3.13-slim
FROM ${BASE}
ENV OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 PYTHONDONTWRITEBYTECODE=1
RUN python -m pip install --disable-pip-version-check --only-binary=:all: --no-cache-dir numpy==2.2.6 onnxruntime==1.23.2 tokenizers==0.22.1 Pillow==11.3.0 "psycopg[binary]==3.2.10"
WORKDIR /lab
USER 65534:65534
ENTRYPOINT ["python","-B"]
