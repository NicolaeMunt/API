FROM python:3.13-slim
RUN pip install --no-cache-dir pymongo==4.10.1
WORKDIR /app
COPY controller.py .
USER nobody
ENTRYPOINT ["python", "-u", "controller.py"]
