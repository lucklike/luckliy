# Java argument code

Build the value of parameter **{{parameterName}}** — `{{parameterType}}`.

Use this mode when JSON cannot express the value: an interface, an abstract
class, a generic type or a class without a no-arg constructor.

## How it works

- The launcher compiles this class with your project classpath and creates it as
  a Spring bean, so it can use any class from the module.
- Keep `@Component`, the class name and the `create()` signature. `@Autowired` /
  `@Value` fields are injected from the running Spring context.
- Return the argument value from `create()`. Fields, imports, helper methods and
  nested types are allowed.
- **Reset** restores this template and discards every change. The **Restore**
  link in the error hint only repairs the skeleton and keeps your code.

## Example

```java
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

@Component
public class {{className}} {
    @Autowired
    private ObjectMapper objectMapper; // injected from the running Spring context

    public EventListener create() throws Throwable {
        return new EventListener() {
            @Override
            public void onEvent(Object event) {
                System.out.println(objectMapper.writeValueAsString(event));
            }
        };
    }
}
```

The example assumes an interface parameter and a type imported by the code.
Replace the types and the body with your own logic.
