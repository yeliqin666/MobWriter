FROM python:3.13-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && useradd --system --uid 10001 sync && mkdir data && chown sync data
COPY service.py providers.py github_setup.py wsgi.py ./
USER sync
VOLUME ["/app/data"]
EXPOSE 8000
CMD ["gunicorn", "--bind=:8000", "--workers=2", "--threads=4", "wsgi:app"]
