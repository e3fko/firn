FROM python:3.13-slim
WORKDIR /app
COPY constraints.txt ./
COPY backend ./backend
COPY web ./web
RUN pip install --no-cache-dir -c constraints.txt ./backend \
    && useradd --create-home firn && mkdir /data && chown firn /data
USER firn
ENV FIRN_DB=/data/firn.sqlite3 FIRN_WEB=/app/web FIRN_HOST=0.0.0.0
EXPOSE 8000
HEALTHCHECK --interval=30s --timeout=3s CMD python -c "import urllib.request as u; u.urlopen('http://127.0.0.1:8000/health', timeout=2)"
CMD ["firn"]
