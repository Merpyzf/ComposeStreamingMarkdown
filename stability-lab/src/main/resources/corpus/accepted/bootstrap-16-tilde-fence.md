~~~python
def markdown(value: str) -> str:
    if value == "~~~":
        return "```not a close```"
    return value
~~~

Trailing paragraph is outside the fence.
