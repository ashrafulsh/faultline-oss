ARG BASE_IMAGE
FROM ${BASE_IMAGE}
RUN apk add --no-cache net-snmp-tools
USER 10001:10001
ENTRYPOINT ["snmpinform"]
