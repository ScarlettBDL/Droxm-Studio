// Túnel con dirección fija: publica el servidor local en el dominio de ngrok del usuario.
// La clave llega por la variable NGROK_AUTHTOKEN para que no se vea en la lista de procesos.
package main

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"strings"
	"sync/atomic"
	"time"

	"golang.ngrok.com/ngrok"
	"golang.ngrok.com/ngrok/config"
)

func main() {
	if len(os.Args) < 2 {
		fmt.Println("uso: ngroktun <puerto> [dominio]")
		os.Exit(2)
	}
	target, err := url.Parse("http://127.0.0.1:" + os.Args[1])
	if err != nil {
		fail(err)
	}
	var options []config.HTTPEndpointOption
	if len(os.Args) > 2 && os.Args[2] != "" {
		options = append(options, config.WithDomain(os.Args[2]))
	}
	// ngrok reintenta solo: si en un rato no conectó, se avisa con el último error en vez de quedar colgado.
	var last atomic.Value
	last.Store("sin respuesta")
	limit := time.AfterFunc(30*time.Second, func() {
		fail(fmt.Errorf("no se pudo conectar con ngrok: %s", last.Load()))
	})
	tunnel, err := ngrok.Listen(context.Background(), config.HTTPEndpoint(options...), ngrok.WithAuthtokenFromEnv(),
		ngrok.WithDisconnectHandler(func(_ context.Context, _ ngrok.Session, err error) {
			if err == nil {
				return
			}
			last.Store(err.Error())
			// Con la clave o el dominio mal no sirve reintentar.
			if strings.Contains(err.Error(), "ERR_NGROK") {
				fail(err)
			}
		}))
	limit.Stop()
	if err != nil {
		fail(err)
	}
	address := tunnel.URL()
	if !strings.HasPrefix(address, "http") {
		address = "https://" + address
	}
	fmt.Println("URL " + address)
	fail(http.Serve(tunnel, httputil.NewSingleHostReverseProxy(target)))
}

func fail(err error) {
	// Una sola línea para que la app la pueda mostrar.
	fmt.Println(strings.ReplaceAll(err.Error(), "\n", " "))
	os.Exit(1)
}
