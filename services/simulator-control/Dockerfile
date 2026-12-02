FROM python:3.12-slim
WORKDIR /app
COPY services/simulator-control/requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir -r requirements.txt && useradd --uid 10001 --create-home app && mkdir /reports && chown app:app /reports
COPY simulator /app/simulator
COPY services/simulator-control/app /app/app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 SIM_REPORT_DIR=/reports SIM_DATA_DIR=/data
USER 10001:10001
EXPOSE 8087
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8087", "--workers", "1", "--no-access-log"]
