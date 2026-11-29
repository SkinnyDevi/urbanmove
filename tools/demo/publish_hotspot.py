"""Publica un DemandHotspotDetected de prueba en el bus local (LocalStack) para que relocation cree una orden.

Sustituye al relocation-engine del bloque C mientras no exista. Uso, desde la raíz del repo:
    python tools/demo/publish_hotspot.py <zona_destino> <zona_origen> <BIKE|SCOOTER> <cantidad>
    python tools/demo/publish_hotspot.py triana tafira BIKE 2
"""
import datetime
import json
import subprocess
import sys
import uuid
from pathlib import Path

TOPIC = "arn:aws:sns:us-east-1:000000000000:urbanmove-domain-events"
EXAMPLE = Path(__file__).resolve().parents[2] / "docs/contracts/asyncapi/examples/DemandHotspotDetected.json"


def utc_now() -> str:
    now = datetime.datetime.now(datetime.timezone.utc)
    return now.strftime("%Y-%m-%dT%H:%M:%S.") + f"{now.microsecond // 1000:03d}Z"


def main() -> None:
    if len(sys.argv) != 5 or sys.argv[3] not in ("BIKE", "SCOOTER") or not sys.argv[4].isdigit():
        sys.exit(__doc__)
    target, source, vehicle_type, quantity = sys.argv[1], sys.argv[2], sys.argv[3], int(sys.argv[4])
    event = json.loads(EXAMPLE.read_text(encoding="utf-8"))
    event.update(eventId=str(uuid.uuid4()), correlationId=str(uuid.uuid4()), timestamp=utc_now())
    event["payload"].update(zoneId=target, vehicleType=vehicle_type, suggestedSourceZoneId=source,
                            suggestedQuantity=quantity)
    subprocess.run(
        ["docker", "compose", "exec", "-T", "localstack", "awslocal", "sns", "publish",
         "--topic-arn", TOPIC, "--message", json.dumps(event),
         "--message-attributes", json.dumps({"eventType": {"DataType": "String",
                                                            "StringValue": "DemandHotspotDetected"}})],
        check=True, stdout=subprocess.DEVNULL)
    print(f"Publicado DemandHotspotDetected: {quantity} x {vehicle_type} de {source} a {target} "
          f"(correlationId {event['correlationId']})")


if __name__ == "__main__":
    main()
