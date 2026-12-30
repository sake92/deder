---
title: Blog
description: Posts about how Deder works, and why
pagination:
  enabled: false
---

# {{ page.title }}


{% for p in site.data.project.blog_posts %}- [{{ p.label }}]({{ p.url }})
{% endfor %}
