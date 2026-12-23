FROM python:3.12-slim-bookworm
ENV OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 NUMEXPR_NUM_THREADS=1
RUN pip install --no-cache-dir pandas==2.3.3 numpy==2.3.5 langgraph==1.3.6
RUN mkdir -p /run/analysis && chown 10001:10001 /run/analysis
COPY server.py worker.py routing.py /opt/
USER 10001:10001
ENTRYPOINT ["python","-IB","/opt/server.py"]
