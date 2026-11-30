FROM python:3.13-slim

WORKDIR /app
RUN pip install --no-cache-dir pillow
COPY bff ./bff
COPY static ./static
COPY run.py ./run.py

ENV BFF_HOST=0.0.0.0
ENV BFF_PORT=8080
ENV BFF_DB_PATH=/data/warehouse.db
ENV BFF_MEDIA_DIR=/data/media

EXPOSE 8080
VOLUME ["/data"]

CMD ["python", "run.py"]
