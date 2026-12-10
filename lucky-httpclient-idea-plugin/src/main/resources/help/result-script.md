# Result script

Runs in the launcher after the method returns. The value returned from
`handle()` is what the Result tab displays.

**Declared result type:** `{{resultType}}`

## How it works

- `result` is the raw method return value with the declared type; `void` methods
  receive `null`.
- Keep `@Component`, the class name and the `handle(...)` signature.
  `@Autowired` / `@Value` fields are injected from the running Spring context.
- Blocking work needs its own timeout: the invoke RPC fails after 60 seconds.
  Files written here are local to the launcher process.
- **Reset** restores this template and discards every change. The **Restore**
  link in the error hint only repairs the skeleton and keeps your code.

## Example: keep only part of the result

```java
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class {{scriptClass}} {
    public Object handle(List<String> result) throws Throwable {
        return result.stream().limit(10).toList();
    }
}
```

The example assumes a `List<String>` result; adapt it to the declared type above.
