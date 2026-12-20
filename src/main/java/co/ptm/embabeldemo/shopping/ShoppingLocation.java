package co.ptm.embabeldemo.shopping;

public record ShoppingLocation(String city, String country) {

  public String displayName() {
    return java.util.stream.Stream.of(city, country)
        .filter(value -> value != null && !value.isBlank())
        .distinct()
        .collect(java.util.stream.Collectors.joining(", "));
  }
}
