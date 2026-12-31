"""Live checks. Reusing an id with changed strategy must never return the first reply."""
from run46 import send,rows
from uuid import uuid4
from json import dumps

room=send("conversations",{})[0]["conversationId"]
body=dict(question=rows("blind.jsonl")[0]["question"],conversationId=room,requestId=str(uuid4()))
initial=send("answers",body)[0]
assert initial.get("traceId"),initial.get("error")
again,headers,_=send("answers",body)
assert initial.get("answer")==again.get("answer") and initial["outcome"]==again["outcome"]
contrast=send("answers",body,headers={"X-Rerag-Strategy":"ADVANCED"})[0]
stream=send("answers/stream",dict(body,requestId=str(uuid4())))[0]
print(dumps(dict(first=initial["outcome"],repeat=again["outcome"],different=contrast.get("error"),
                 repeatSteps=headers.get("X-Rerag-Steps"),stream=stream.get("outcome"),steps=stream.get("steps"))))
assert contrast.get("error")==409 and stream.get("steps") and headers.get("X-Rerag-Steps")=="REPLAY"
